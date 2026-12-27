'use strict';

/*
 * Door camera page (/camera): the camera view as a page of its own, so Back of the browser closes it and the camera
 * has an address. The camera button of the console opens it outside the wall tablet shell, which has its own view.
 * Nothing here follows the door bell.
 */

const DOOR_CAMERA_PATH = '/rest/doorcamera';
// the relay only: the door opener of /rest/doorcamera also shows the camera on the wall tablet
const DOOR_OPENER_PATH = '/rest/servletActions/action?id=openDoor&action=perform';
const CONSOLE_PATH = '/';
// the page is left after this time without a touch, so a forgotten page takes no stream
const IDLE_SECONDS = 60;
const ACTIVITY_EVENTS = ['pointerdown', 'keydown', 'wheel', 'touchstart'];

let doorCamera;
// path of the camera stream; null = not known yet
let streamUrl = null;
let shown = false;
let idleTimer = null;

window.addEventListener('load', async () => {
    doorCamera = new DoorCamera(document.getElementById('doorCamera'), {onHome: leave, onOpen: openDoor});
    ACTIVITY_EVENTS.forEach(type => document.addEventListener(type, restartIdleTimer, {passive: true}));
    // a page nobody looks at takes no stream
    document.addEventListener('visibilitychange', () => document.hidden ? stop() : start());
    window.addEventListener('pagehide', stop);
    // a page that Back or Forward brought back as it was left
    window.addEventListener('pageshow', event => {
        if (event.persisted) {
            start();
        }
    });

    streamUrl = await findStream();
    if (streamUrl === null) {
        location.replace(CONSOLE_PATH);
        return;
    }
    start();
});

/** @returns the path of the stream, null when home-controller has no door camera */
async function findStream() {
    try {
        // without a door camera the request is redirected to the default page
        const response = await fetch(getBaseUrl() + DOOR_CAMERA_PATH, {cache: 'no-cache', redirect: 'manual'});
        if (response.ok) {
            return (await response.json()).streamUrl || null;
        }
    } catch (e) {
        console.warn('Door camera request failed', e);
    }
    return null;
}

function start() {
    if (streamUrl === null || shown || document.hidden) {
        return;
    }
    shown = true;
    doorCamera.show(streamUrl);
    restartIdleTimer();
}

function stop() {
    if (!shown) {
        return;
    }
    shown = false;
    clearTimeout(idleTimer);
    doorCamera.hide();
}

function restartIdleTimer() {
    clearTimeout(idleTimer);
    if (shown) {
        idleTimer = setTimeout(leave, IDLE_SECONDS * 1000);
    }
}

/** Back to the page the camera was opened from; to the console when it was opened by its address. */
function leave() {
    stop();
    if (history.length > 1 && document.referrer.startsWith(location.origin + '/')) {
        history.back();
    } else {
        location.replace(CONSOLE_PATH);
    }
}

function openDoor() {
    fetch(getBaseUrl() + DOOR_OPENER_PATH)
        .then(response => {
            if (!response.ok) {
                console.error(`Door opener failed with ${response.status}`);
            }
        })
        .catch(e => console.error('Door opener failed', e));
}
