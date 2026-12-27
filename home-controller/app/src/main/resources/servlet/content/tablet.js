'use strict';

/*
 * Shell page of the wall tablet (/tablet): the console in an iframe, the photo frame as a layer above it and the
 * door camera as a layer above both.
 * The frame starts after a time without a touch; the console is hidden meanwhile, so it does not poll.
 * The camera covers the view that is shown, and that view comes back after it. home-controller says over a web
 * socket when to show it (door bell, movement at the entrance); the camera button of the frame or of the console
 * opens it on demand. The console shows its photo frame and camera buttons only here: the page marks the console
 * document with body classes and gives it window.tabletShell to call.
 * The page reports itself to home-controller (sign of life: loaded, visible again, touched), which keeps the screen
 * on and resumes the screen control.
 */

// set before a reload for a new daily set, so the reloaded page starts in the frame
const SHOW_FRAME_ON_LOAD_KEY = 'tablet.showFrameOnLoad';
const ACTIVITY_EVENTS = ['pointerdown', 'keydown', 'wheel', 'touchstart'];
const SIGN_OF_LIFE_URL = '/rest/photoframe/touch';
const TOUCH_REPORT_MS = 30 * 1000;
const DOOR_CAMERA_PATH = '/rest/doorcamera';
const DOOR_CAMERA_SOCKET_PATH = '/web-socket/tablet';
// how often the page asks for a door camera while home-controller has none
const DOOR_CAMERA_PROBE_MS = 30 * 1000;
// a camera shown by home-controller is closed when the connection to it is lost for this long
const SOCKET_LOST_MS = 10 * 1000;

let consoleFrame;
let photoFrame;
let doorCamera;
let idleTimer = null;
let lastTouchReport = 0;
// null = no camera view; 'server' = shown by home-controller; 'demand' = opened by a camera button
let cameraView = null;
// the view the camera covers: true = the photo frame, false = the console
let frameUnderCamera = false;
let cameraStreamUrl = null;
let cameraDemandTimer = null;
let cameraSocket = null;
let socketLostTimer = null;

window.onload = function () {
    const config = getPhotoFrameConfig();
    consoleFrame = document.getElementById('console');
    photoFrame = new PhotoFrame(document.getElementById('photoFrame'), config, showConsole, reloadForNewSet,
        () => openCamera('demand'));
    doorCamera = new DoorCamera(document.getElementById('doorCamera'),
        {onHome: onCameraHome, onPhotos: onCameraPhotos, onOpen: () => doorCamera.openDoorWithView()});
    // called by the buttons of the console
    window.tabletShell = {showFrame, openCamera: () => openCamera('demand')};

    ACTIVITY_EVENTS.forEach(type => document.addEventListener(type, onActivity, {passive: true}));
    // the first console document is already loaded here (window.onload waits for the iframe), and the document
    // changes with every navigation inside the iframe
    watchConsole();
    consoleFrame.addEventListener('load', watchConsole);

    document.addEventListener('visibilitychange', () => {
        if (!document.hidden) {
            reportSignOfLife('visible');
            // the state may have changed while the page slept
            if (cameraSocket !== null && cameraSocket.isOpen()) {
                cameraSocket.send('state');
            }
        }
    });
    reportSignOfLife('load');
    connectDoorCamera();

    if (takeShowFrameOnLoad() || location.hash === '#frame') {
        showFrame();
    } else {
        restartIdleTimer();
    }

    function watchConsole() {
        try {
            ACTIVITY_EVENTS.forEach(type => consoleFrame.contentDocument.addEventListener(type, onActivity, {passive: true}));
        } catch (e) {
            console.error('Tablet: cannot watch the console for touches', e);
        }
        markConsole();
    }

    /** Body classes of the console document: in-tablet shows its tablet buttons, has-camera the camera one. */
    function markConsole() {
        try {
            const body = consoleFrame.contentDocument.body;
            if (body !== null) {
                body.classList.add('in-tablet');
                body.classList.toggle('has-camera', cameraStreamUrl !== null);
            }
        } catch (e) {
            console.error('Tablet: cannot mark the console', e);
        }
    }

    function onActivity() {
        if (Date.now() - lastTouchReport >= TOUCH_REPORT_MS) {
            reportSignOfLife('touch');
        }
        if (cameraView === 'demand') {
            restartCameraDemandTimer();
        }
        if (consoleFrame.hidden) {
            return;
        }
        restartIdleTimer();
    }

    function restartIdleTimer() {
        clearTimeout(idleTimer);
        idleTimer = setTimeout(showFrame, config.idleSeconds * 1000);
    }

    function showFrame() {
        clearTimeout(idleTimer);
        consoleFrame.hidden = true;
        photoFrame.show();
    }

    function showConsole() {
        photoFrame.hide();
        consoleFrame.hidden = false;
        restartIdleTimer();
    }

    /** Covers the shown view with the camera; a view on demand is taken over by one of home-controller. */
    function openCamera(kind) {
        if (cameraStreamUrl === null) {
            return;
        }
        if (cameraView === null) {
            frameUnderCamera = consoleFrame.hidden;
            clearTimeout(idleTimer);
            consoleFrame.hidden = true;
            if (frameUnderCamera) {
                photoFrame.pause();
            }
            doorCamera.show(cameraStreamUrl);
        }
        cameraView = kind;
        clearTimeout(cameraDemandTimer);
        if (kind === 'demand') {
            restartCameraDemandTimer();
        }
    }

    /** target: 'under' = the view under the camera, 'console', or 'frame' (the frame under it, or a new one). */
    function closeCamera(target) {
        if (cameraView === null) {
            return;
        }
        cameraView = null;
        clearTimeout(cameraDemandTimer);
        doorCamera.hide();
        if (frameUnderCamera && target !== 'console') {
            photoFrame.resume();
        } else if (target === 'frame') {
            showFrame();
        } else {
            showConsole();
        }
    }

    /** Home of the camera view. A view on demand is local to the page, so home-controller hears only of its own. */
    function onCameraHome() {
        endCameraByUser('console');
    }

    /** The photos button of the camera view: ends it like Home, but goes to the photo frame. */
    function onCameraPhotos() {
        endCameraByUser('frame');
    }

    function endCameraByUser(target) {
        if (cameraView === 'server') {
            doorCamera.reportHome();
        }
        closeCamera(target);
    }

    function restartCameraDemandTimer() {
        clearTimeout(cameraDemandTimer);
        cameraDemandTimer = setTimeout(() => closeCamera('under'), config.cameraSeconds * 1000);
    }

    /**
     * Opens the socket once home-controller has a door camera (the stream address is set there), and asks again
     * later while it has none. Whether the camera itself answers plays no role here.
     */
    async function connectDoorCamera() {
        let state = null;
        try {
            // without a door camera the request is redirected to the default page
            const response = await fetch(getBaseUrl() + DOOR_CAMERA_PATH, {cache: 'no-cache', redirect: 'manual'});
            if (response.ok) {
                state = await response.json();
            }
        } catch (e) {
            console.warn('Tablet: door camera request failed', e);
        }
        if (state === null || !state.streamUrl) {
            setTimeout(connectDoorCamera, DOOR_CAMERA_PROBE_MS);
            return;
        }
        // the same server as the buttons of the camera view: http -> ws, https -> wss
        cameraSocket = new SimpleWebSocket(getBaseUrl().replace(/^http/, 'ws') + DOOR_CAMERA_SOCKET_PATH);
        cameraSocket.onmessage = onCameraState;
        cameraSocket.onopen = () => {
            clearTimeout(socketLostTimer);
            socketLostTimer = null;
        };
        cameraSocket.onclose = () => {
            if (socketLostTimer === null) {
                socketLostTimer = setTimeout(() => {
                    socketLostTimer = null;
                    if (cameraView === 'server') {
                        closeCamera('under');
                    }
                }, SOCKET_LOST_MS);
            }
        };
    }

    function onCameraState(state) {
        cameraStreamUrl = state.streamUrl;
        document.getElementById('photoFrame').classList.add('has-camera');
        markConsole();
        if (state.show) {
            openCamera('server');
        } else if (cameraView === 'server') {
            closeCamera('under');
        }
    }
};

// reason: 'load', 'visible' or 'touch'; only a touch is presence during a door camera view
function reportSignOfLife(reason) {
    if (reason === 'touch') {
        lastTouchReport = Date.now();
    }
    fetch(SIGN_OF_LIFE_URL + '?reason=' + reason, {method: 'POST'}).catch(e => console.warn('Tablet: sign of life not sent', e));
}

function reloadForNewSet() {
    try {
        sessionStorage.setItem(SHOW_FRAME_ON_LOAD_KEY, '1');
    } catch (e) {
        console.error('Tablet: cannot store the frame flag', e);
    }
    location.reload();
}

function takeShowFrameOnLoad() {
    try {
        const value = sessionStorage.getItem(SHOW_FRAME_ON_LOAD_KEY);
        sessionStorage.removeItem(SHOW_FRAME_ON_LOAD_KEY);
        return value === '1';
    } catch (e) {
        return false;
    }
}
