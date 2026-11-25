'use strict';

/*
 * Shell page of the wall tablet (/tablet): the console in an iframe and the photo frame as a layer above it.
 * The frame starts after a time without a touch; the console is hidden meanwhile, so it does not poll.
 */

// set before a reload for a new daily set, so the reloaded page starts in the frame
const SHOW_FRAME_ON_LOAD_KEY = 'tablet.showFrameOnLoad';
const ACTIVITY_EVENTS = ['pointerdown', 'keydown', 'wheel', 'touchstart'];

let consoleFrame;
let photoFrame;
let idleTimer = null;

window.onload = function () {
    const config = getPhotoFrameConfig();
    consoleFrame = document.getElementById('console');
    photoFrame = new PhotoFrame(document.getElementById('photoFrame'), config, showConsole, reloadForNewSet);

    ACTIVITY_EVENTS.forEach(type => document.addEventListener(type, onActivity, {passive: true}));
    // the first console document is already loaded here (window.onload waits for the iframe), and the document
    // changes with every navigation inside the iframe
    watchConsole();
    consoleFrame.addEventListener('load', watchConsole);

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
    }

    function onActivity() {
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
};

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
