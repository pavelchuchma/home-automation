'use strict';

/**
 * Photo frame view of the tablet shell: the daily set of photoFrame.py as a slideshow.
 * <p>
 * Three image elements hold the previous, the current and the next photo, so a swipe shows a photo at once.
 * The element of a photo is chosen by its step modulo 3; the step is the position without the wrap-around of
 * the set, so the three neighbours always have different elements.
 */
class PhotoFrame {
    static POSITION_KEY = 'photoFrame.position';
    static SWIPE_PX = 50;
    static TAP_PX = 10;
    // a gesture starting this close to the top edge belongs to the Android status bar
    static TOP_EDGE_PX = 30;
    static MANIFEST_CHECK_MS = 10 * 60_000;
    static NO_SET_RETRY_MS = 60_000;

    /**
     * @param root element of the view
     * @param config result of getPhotoFrameConfig()
     * @param onExit called by a swipe down or the home button
     * @param onNewSet called when the server has a new daily set
     */
    constructor(root, config, onExit, onNewSet) {
        this.root = root;
        this.config = config;
        this.onExit = onExit;
        this.onNewSet = onNewSet;
        this.images = Array.from(root.querySelectorAll('img.photo'));
        this.caption = root.querySelector('.caption');
        this.buttons = root.querySelector('.buttons');
        this.message = root.querySelector('.message');
        this.set = null;
        this.step = 0;
        this.shown = false;
        this.photoTimer = null;
        this.controlsTimer = null;
        this.manifestTimer = null;
        this.gesture = null;

        root.addEventListener('pointerdown', e => this._onPointerDown(e));
        root.addEventListener('pointerup', e => this._onPointerUp(e));
        root.addEventListener('pointercancel', () => this.gesture = null);
        this.buttons.addEventListener('click', e => this._onButton(e));
        document.addEventListener('keydown', e => this._onKey(e));
        document.addEventListener('visibilitychange', () => this._onVisibilityChange());
    }

    show() {
        this.shown = true;
        this.root.hidden = false;
        this._hideControls();
        this._loadSet();
    }

    hide() {
        this.shown = false;
        this.root.hidden = true;
        this._stopTimers();
    }

    _isRunning() {
        return this.shown && !document.hidden;
    }

    _onVisibilityChange() {
        if (!this.shown) {
            return;
        }
        if (document.hidden) {
            this._stopTimers();
        } else {
            this._loadSet();
        }
    }

    _stopTimers() {
        clearTimeout(this.photoTimer);
        clearTimeout(this.manifestTimer);
        this.photoTimer = null;
        this.manifestTimer = null;
    }

    async _loadSet() {
        clearTimeout(this.manifestTimer);
        let set = null;
        try {
            const response = await fetch(getBaseUrl() + '/rest/photoframe/set', {cache: 'no-cache'});
            if (response.ok) {
                set = await response.json();
            } else if (response.status !== 404) {
                console.error(`Photo frame: set request failed with ${response.status}`);
            }
        } catch (e) {
            console.error('Photo frame: set request failed', e);
        }
        if (!this._isRunning()) {
            return;
        }
        if (set === null || set.photos.length === 0) {
            if (this.set === null) {
                this._showMessage('Zatím žádné fotky');
                this.manifestTimer = setTimeout(() => this._loadSet(), PhotoFrame.NO_SET_RETRY_MS);
                return;
            }
            // keep showing the loaded set when the server is not reachable for a while
        } else if (this.set === null) {
            this.set = set;
            this.step = this._readPosition();
            this._showMessage(null);
            this._render();
        } else if (set.id !== this.set.id) {
            this.onNewSet();
            return;
        }
        this.manifestTimer = setTimeout(() => this._loadSet(), PhotoFrame.MANIFEST_CHECK_MS);
        if (this.photoTimer === null) {
            this._restartPhotoTimer();
        }
    }

    _restartPhotoTimer() {
        clearTimeout(this.photoTimer);
        this.photoTimer = null;
        if (this._isRunning() && this.set !== null) {
            this.photoTimer = setTimeout(() => this.move(1), this.config.photoSeconds * 1000);
        }
    }

    /** Moves by delta photos; the set starts again after its end. */
    move(delta) {
        if (this.set === null) {
            return;
        }
        this.step += delta;
        this._writePosition();
        this._render();
        this._restartPhotoTimer();
    }

    _photoIndex(step) {
        const count = this.set.photos.length;
        return ((step % count) + count) % count;
    }

    _image(step) {
        return this.images[((step % 3) + 3) % 3];
    }

    _render() {
        for (const delta of [-1, 1, 0]) {
            const image = this._image(this.step + delta);
            const photo = this.set.photos[this._photoIndex(this.step + delta)];
            const src = `${getBaseUrl()}/rest/photoframe/photo/${photo.day}/${photo.id}.jpg`;
            if (image.getAttribute('src') !== src) {
                image.src = src;
            }
            image.classList.toggle('current', delta === 0);
        }
        this.caption.textContent = PhotoFrame.captionText(this.set.photos[this._photoIndex(this.step)]);
    }

    /** "24. 3. 2026 · Hanoi, Vietnam · 260300 Vietnam trip", without the parts the photo does not have. */
    static captionText(photo) {
        const parts = [];
        const date = photo.time || (photo.day.startsWith('f-') ? null : photo.day);
        if (date) {
            const [year, month, day] = date.substring(0, 10).split('-').map(Number);
            parts.push(`${day}. ${month}. ${year}`);
        }
        if (photo.location) {
            parts.push(photo.location);
        }
        if (photo.folder) {
            parts.push(photo.folder);
        }
        return parts.join(' · ');
    }

    _readPosition() {
        try {
            const position = JSON.parse(localStorage.getItem(PhotoFrame.POSITION_KEY));
            if (position && position.setId === this.set.id && Number.isInteger(position.step)) {
                return position.step;
            }
        } catch (e) {
            console.error('Photo frame: cannot read the position', e);
        }
        return 0;
    }

    _writePosition() {
        try {
            localStorage.setItem(PhotoFrame.POSITION_KEY, JSON.stringify({setId: this.set.id, step: this.step}));
        } catch (e) {
            console.error('Photo frame: cannot store the position', e);
        }
    }

    _showMessage(text) {
        this.message.textContent = text || '';
        this.message.hidden = !text;
    }

    _showControls(withCaption) {
        this.caption.classList.toggle('visible', withCaption && this.set !== null);
        this.buttons.classList.add('visible');
        clearTimeout(this.controlsTimer);
        this.controlsTimer = setTimeout(() => this._hideControls(), this.config.controlsSeconds * 1000);
    }

    _hideControls() {
        clearTimeout(this.controlsTimer);
        this.caption.classList.remove('visible');
        this.buttons.classList.remove('visible');
    }

    _onPointerDown(e) {
        if (e.target.closest('button') || e.clientY < PhotoFrame.TOP_EDGE_PX) {
            this.gesture = null;
            return;
        }
        this.gesture = {x: e.clientX, y: e.clientY};
    }

    _onPointerUp(e) {
        if (this.gesture === null) {
            return;
        }
        const dx = e.clientX - this.gesture.x;
        const dy = e.clientY - this.gesture.y;
        this.gesture = null;
        if (Math.abs(dx) < PhotoFrame.TAP_PX && Math.abs(dy) < PhotoFrame.TAP_PX) {
            this._showControls(true);
        } else if (Math.abs(dx) >= Math.abs(dy) && Math.abs(dx) >= PhotoFrame.SWIPE_PX) {
            this.move(dx < 0 ? 1 : -1);
        } else if (Math.abs(dy) >= PhotoFrame.SWIPE_PX) {
            if (dy > 0) {
                this.onExit();
            } else {
                this._showControls(false);
            }
        }
    }

    _onButton(e) {
        const button = e.target.closest('button');
        if (!button) {
            return;
        }
        switch (button.dataset.action) {
            case 'previous':
                this.move(-1);
                break;
            case 'next':
                this.move(1);
                break;
            case 'home':
                this.onExit();
                return;
        }
        this._showControls(this.caption.classList.contains('visible'));
    }

    // keys for a desktop browser
    _onKey(e) {
        if (!this.shown) {
            return;
        }
        if (e.key === 'ArrowLeft') {
            this.move(-1);
        } else if (e.key === 'ArrowRight') {
            this.move(1);
        } else if (e.key === 'Escape') {
            this.onExit();
        } else if (e.key === ' ') {
            this._showControls(true);
        }
    }
}
