'use strict';

/**
 * Door camera view of the tablet shell and of the camera page: the MJPEG stream of the camera, passed through by
 * home-controller, with the buttons Home, photos (tablet shell only) and door opener over it. The stream is an image
 * element that exists only while the view is shown, so the camera sends nothing otherwise. The page decides when the
 * view is shown.
 */
class DoorCamera {
    static RETRY_MS = 2000;
    // the relay of the door opener stays on this long
    static OPEN_LIT_MS = 5000;
    // the buttons do not act this long after the view appeared, so a tap aimed at the view below opens no door
    static ARM_MS = 1000;
    // a new connection replaces the stream this often: a stream that stopped gives no error, only its last picture
    static REFRESH_MS = 5000;
    // a connection without a picture after this time has failed
    static FIRST_FRAME_MS = 4000;
    static FRAME_POLL_MS = 100;

    /**
     * @param root element of the view
     * @param callbacks onHome: called by the Home button, onOpen: called by the door opener button,
     *                  onPhotos: called by the photos button, for a view that has one
     */
    constructor(root, callbacks) {
        this.root = root;
        this.callbacks = callbacks;
        this.message = root.querySelector('.message');
        this.openButton = root.querySelector('button[data-action="open"]');
        this.streamUrl = null;
        // the picture that is shown
        this.image = null;
        // a new connection that has no picture yet; it lies under the shown one
        this.pending = null;
        this.connections = 0;
        this.armed = false;
        this.frameTimer = null;
        this.refreshTimer = null;
        this.retryTimer = null;
        this.armTimer = null;
        this.litTimer = null;

        root.querySelector('button[data-action="home"]').addEventListener('click', () => this._onHome());
        root.querySelector('button[data-action="photos"]')?.addEventListener('click', () => this._onPhotos());
        this.openButton.addEventListener('click', () => this._onOpen());
    }

    /**
     * @param streamUrl path of the stream on home-controller
     */
    show(streamUrl) {
        this.streamUrl = streamUrl;
        this.root.hidden = false;
        this._showMessage(null);
        this._arm();
        this._connect();
    }

    hide() {
        this.root.hidden = true;
        clearTimeout(this.armTimer);
        clearTimeout(this.litTimer);
        this.openButton.classList.remove('lit');
        this._disconnect();
    }

    /** Tells home-controller that Home or photos ended its view; it mutes the entrance PIR there. */
    reportHome() {
        DoorCamera._post('/home');
    }

    /** Door opener of the tablet shell: home-controller opens the door and holds its view on the tablet. */
    openDoorWithView() {
        DoorCamera._post('/open');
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

    /** Opens a new connection; the picture that is shown stays until the new one has a frame. */
    _connect() {
        this._stopStreamTimers();
        this._remove(this.pending);
        const image = document.createElement('img');
        image.className = 'stream';
        image.alt = '';
        image.onerror = () => this._onError(image);
        image.src = this._connectionUrl();
        this.root.insertBefore(image, this.message.nextSibling);
        this.pending = image;
        const started = Date.now();
        this.frameTimer = setInterval(() => {
            if (image.naturalWidth > 0) {
                this._onFirstFrame();
            } else if (Date.now() - started >= DoorCamera.FIRST_FRAME_MS) {
                this._onFailed();
            }
        }, DoorCamera.FRAME_POLL_MS);
    }

    /**
     * The same server as the state and the buttons. Each connection has its own address, so the browser cannot
     * answer it from a connection it already has.
     */
    _connectionUrl() {
        const url = new URL(getBaseUrl() + this.streamUrl);
        url.searchParams.set('connection', String(++this.connections));
        return url.toString();
    }

    _onFirstFrame() {
        this._stopStreamTimers();
        this._remove(this.image);
        this.image = this.pending;
        this.pending = null;
        this._showMessage(null);
        this.refreshTimer = setTimeout(() => this._connect(), DoorCamera.REFRESH_MS);
    }

    _onError(image) {
        if (image === this.pending) {
            this._onFailed();
        } else if (this.pending === null) {
            this._connect();
        }
    }

    _onFailed() {
        this._disconnect();
        this._showMessage('Kamera nedostupná');
        this.retryTimer = setTimeout(() => this._connect(), DoorCamera.RETRY_MS);
    }

    _disconnect() {
        this._stopStreamTimers();
        this._remove(this.image);
        this._remove(this.pending);
        this.image = null;
        this.pending = null;
    }

    _stopStreamTimers() {
        clearInterval(this.frameTimer);
        clearTimeout(this.refreshTimer);
        clearTimeout(this.retryTimer);
    }

    /** Ends the stream: an image only taken out of the document would go on loading. */
    _remove(image) {
        if (image !== null) {
            image.onerror = null;
            image.removeAttribute('src');
            image.remove();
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

    _onPhotos() {
        if (this.armed) {
            this.callbacks.onPhotos();
        }
    }

    _onOpen() {
        if (!this.armed) {
            return;
        }
        this.callbacks.onOpen();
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
