'use strict';

/**
 * Door camera view of the tablet shell: the MJPEG stream of the camera with the buttons Home and door opener over
 * it. The stream is an image element that exists only while the view is shown, so the camera sends nothing
 * otherwise. The shell decides when the view is shown.
 */
class DoorCamera {
    static RETRY_MS = 2000;
    // the relay of the door opener stays on this long
    static OPEN_LIT_MS = 5000;
    // the buttons do not act this long after the view appeared, so a tap aimed at the view below opens no door
    static ARM_MS = 1000;

    /**
     * @param root element of the view
     * @param callbacks onHome: called by the Home button
     */
    constructor(root, callbacks) {
        this.root = root;
        this.callbacks = callbacks;
        this.message = root.querySelector('.message');
        this.openButton = root.querySelector('button[data-action="open"]');
        this.streamUrl = null;
        this.image = null;
        this.armed = false;
        this.retryTimer = null;
        this.armTimer = null;
        this.litTimer = null;

        root.querySelector('button[data-action="home"]').addEventListener('click', () => this._onHome());
        this.openButton.addEventListener('click', () => this._onOpen());
    }

    show(streamUrl) {
        this.streamUrl = streamUrl;
        this.root.hidden = false;
        this._showMessage(null);
        this._arm();
        this._connect();
    }

    hide() {
        this.root.hidden = true;
        clearTimeout(this.retryTimer);
        clearTimeout(this.armTimer);
        clearTimeout(this.litTimer);
        this.openButton.classList.remove('lit');
        this._removeImage();
    }

    /** Tells home-controller that Home ended its view; it mutes the entrance PIR there. */
    reportHome() {
        DoorCamera._post('/home');
    }

    _arm() {
        this.armed = false;
        this.root.classList.add('unarmed');
        clearTimeout(this.armTimer);
        this.armTimer = setTimeout(() => {
            this.armed = true;
            this.root.classList.remove('unarmed');
        }, DoorCamera.ARM_MS);
    }

    _connect() {
        clearTimeout(this.retryTimer);
        this._removeImage();
        const image = document.createElement('img');
        image.className = 'stream';
        image.alt = '';
        image.onload = () => this._showMessage(null);
        image.onerror = () => {
            this._showMessage('Kamera nedostupná');
            this.retryTimer = setTimeout(() => this._connect(), DoorCamera.RETRY_MS);
        };
        image.src = this.streamUrl;
        this.root.insertBefore(image, this.message.nextSibling);
        this.image = image;
    }

    /** Ends the stream: an image only taken out of the document would go on loading. */
    _removeImage() {
        if (this.image !== null) {
            this.image.onload = null;
            this.image.onerror = null;
            this.image.removeAttribute('src');
            this.image.remove();
            this.image = null;
        }
    }

    _showMessage(text) {
        this.message.textContent = text || '';
        this.message.hidden = !text;
    }

    _onHome() {
        if (this.armed) {
            this.callbacks.onHome();
        }
    }

    _onOpen() {
        if (!this.armed) {
            return;
        }
        DoorCamera._post('/open');
        this.openButton.classList.add('lit');
        clearTimeout(this.litTimer);
        this.litTimer = setTimeout(() => this.openButton.classList.remove('lit'), DoorCamera.OPEN_LIT_MS);
    }

    static _post(subPath) {
        fetch(`${getBaseUrl()}/rest/doorcamera${subPath}`, {method: 'POST'})
            .then(response => {
                if (!response.ok) {
                    console.error(`Door camera: ${subPath} failed with ${response.status}`);
                }
            })
            .catch(e => console.error(`Door camera: ${subPath} failed`, e));
    }
}
