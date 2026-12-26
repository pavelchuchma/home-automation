'use strict';

/**
 * Photo frame view of the tablet shell: the daily set of photoFrame.py as a slideshow, and the day view, which
 * browses the day of a photo by hand.
 * <p>
 * Three image elements hold the previous, the current and the next photo, so a swipe shows a photo at once.
 * The element of a photo is chosen by a slot number modulo 3 that moves by one with every move, so the three
 * neighbours always have different elements. In the random slideshow the slot is the step, the position without
 * the wrap-around of the set; the day view counts its own slot from there.
 */
class PhotoFrame {
    static POSITION_KEY = 'photoFrame.position';
    static SWIPE_PX = 50;
    static TAP_PX = 10;
    // a gesture starting this close to the top edge belongs to the Android status bar
    static TOP_EDGE_PX = 30;
    static MANIFEST_CHECK_MS = 10 * 60_000;
    static NO_SET_RETRY_MS = 60_000;
    static DAY_POLL_MS = 1000;
    static NOTICE_MS = 3000;
    // the question of 🚫 closes without a block after this time
    static BLOCK_CONFIRM_MS = 15_000;
    // an unsaved rotation is dropped after this time without a touch
    static TURN_CONFIRM_MS = 15_000;
    static TURN_POLL_MS = 1000;
    // a rotation with a lost answer of the server counts as saved when the photo changes within this time
    static TURN_UNKNOWN_MS = 60_000;
    static TURN_FAILURES = {
        failed: 'Otočení se neuložilo, fotka na disku je beze změny',
        not_shown: 'Fotka na disku je otočená, rámeček ji tak ukáže až později',
        unknown: 'Nepodařilo se zjistit, jestli se otočení uložilo',
    };
    static FAILURE_MS = 10_000;
    // a download link has about 75 characters: 37 modules, and 4 of quiet zone on each side
    static QR_CELL_PX = 8;

    /**
     * @param root element of the view
     * @param config result of getPhotoFrameConfig()
     * @param onExit called by a swipe down or the home button
     * @param onNewSet called when the server has a new daily set
     * @param onCamera called by the camera button
     */
    constructor(root, config, onExit, onNewSet, onCamera) {
        this.root = root;
        this.config = config;
        this.onExit = onExit;
        this.onNewSet = onNewSet;
        this.onCamera = onCamera;
        this.images = Array.from(root.querySelectorAll('img.photo'));
        this.caption = root.querySelector('.caption');
        this.buttons = root.querySelector('.buttons');
        this.message = root.querySelector('.message');
        this.loading = root.querySelector('.loading');
        this.failure = root.querySelector('.failure');
        this.failureTimer = null;
        this.confirm = root.querySelector('.confirm');
        this.sharePanel = root.querySelector('.share');
        this.shareCode = this.sharePanel.querySelector('.code');
        this.set = null;
        this.step = 0;
        this.day = null;
        // ids blocked on this page; the server takes them out of its files a moment later
        this.blocked = new Set();
        // id of the photo that 🚫 asks about while its question is open
        this.blockAsked = null;
        this.confirmTimer = null;
        // id of the photo whose download link is asked for or shown as a QR code
        this.shareAsked = null;
        this.shareTimer = null;
        // rotation on the screen that is not saved yet: id, day and degrees clockwise
        this.turning = null;
        this.turnTimer = null;
        // saved rotations by photo id that the image on the screen does not have yet: degrees, inFlight
        this.turned = new Map();
        this.shown = false;
        this.paused = false;
        this.photoTimer = null;
        this.controlsTimer = null;
        this.manifestTimer = null;
        this.noticeTimer = null;
        this.gesture = null;

        root.addEventListener('pointerdown', e => this._onPointerDown(e));
        root.addEventListener('pointerup', e => this._onPointerUp(e));
        root.addEventListener('pointercancel', () => this.gesture = null);
        this.buttons.addEventListener('click', e => this._onButton(e));
        this.confirm.addEventListener('click', e => this._onConfirmButton(e));
        this.sharePanel.addEventListener('click', e => this._onShareButton(e));
        document.addEventListener('keydown', e => this._onKey(e));
        document.addEventListener('visibilitychange', () => this._onVisibilityChange());
    }

    show() {
        this.shown = true;
        this.paused = false;
        this.root.hidden = false;
        this._hideControls();
        this._loadSet();
    }

    hide() {
        this.shown = false;
        this.paused = false;
        this.root.hidden = true;
        this._closeConfirm();
        this._closeShare();
        this._closeTurn();
        this._leaveDay(false);
        this._stopTimers();
    }

    /** Another view covers the frame: everything stops, but the photo and the day view stay. */
    pause() {
        if (!this.shown || this.paused) {
            return;
        }
        this.paused = true;
        this._closeConfirm();
        this._closeShare();
        this._closeTurn();
        this._stopTimers();
        this._hideControls();
        if (this.day !== null) {
            clearTimeout(this.day.pollTimer);
            clearTimeout(this.day.returnTimer);
        }
    }

    /** The frame is seen again: the same photo, with its time from zero. */
    resume() {
        if (!this.paused) {
            return;
        }
        this.paused = false;
        this._render();
        this._restartPhotoTimer();
        this._loadSet();
        if (this.day !== null) {
            this._restartDayReturnTimer();
            if (this.day.running || this.day.photos === null) {
                this._pollDay();
            }
        }
    }

    _isRunning() {
        return this.shown && !this.paused && !document.hidden;
    }

    _onVisibilityChange() {
        if (!this.shown) {
            return;
        }
        if (document.hidden) {
            this._closeConfirm();
            this._closeShare();
            this._closeTurn();
            this._leaveDay(false);
            this._stopTimers();
        } else {
            this._render();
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
        } else {
            this._takeOverTurns(set);
        }
        this.manifestTimer = setTimeout(() => this._loadSet(), PhotoFrame.MANIFEST_CHECK_MS);
        if (this.photoTimer === null) {
            this._restartPhotoTimer();
        }
    }

    _restartPhotoTimer() {
        clearTimeout(this.photoTimer);
        this.photoTimer = null;
        if (this._isRunning() && this.set !== null && this.day === null && !this._isHeld()) {
            this.photoTimer = setTimeout(() => this.move(1), this.config.photoSeconds * 1000);
        }
    }

    /** Moves by delta photos: in the set, which starts again after its end, or in the day view. */
    move(delta) {
        if (this.set === null) {
            return;
        }
        if (this.day !== null) {
            this._dayMove(delta);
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

    _setPhoto(step) {
        return this.set.photos[this._photoIndex(step)];
    }

    _image(slot) {
        return this.images[((slot % 3) + 3) % 3];
    }

    _render() {
        if (this.set === null) {
            return;
        }
        if (this.day !== null) {
            this._renderDay();
            return;
        }
        this._renderPhotos(this.step, this._setPhoto(this.step - 1), this._setPhoto(this.step),
            this._setPhoto(this.step + 1));
        this.caption.textContent = PhotoFrame.captionText(this._setPhoto(this.step));
    }

    /** Shows current in the element of slot and loads the neighbours that exist into the elements beside it. */
    _renderPhotos(slot, previous, current, next) {
        for (const [delta, photo] of [[-1, previous], [1, next], [0, current]]) {
            const image = this._image(slot + delta);
            if (photo) {
                const src = PhotoFrame.photoUrl(photo);
                if (image.getAttribute('src') !== src) {
                    image.src = src;
                }
                image.dataset.photo = photo.id;
            }
            image.classList.toggle('current', delta === 0);
        }
        this._applyTurns();
    }

    /** The EXIF orientation is a part of the address: a rotated photo is another one for the browser cache. */
    static photoUrl(photo) {
        return `${getBaseUrl()}/rest/photoframe/photo/${photo.day}/${photo.id}.jpg${photo.o ? `?o=${photo.o}` : ''}`;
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

    /** A small note in the corner: "loading" while text is set, or a notice that hides by itself. */
    _showLoading(text, notice = false) {
        clearTimeout(this.noticeTimer);
        this.loading.textContent = text || '';
        this.loading.hidden = !text;
        if (text && notice) {
            this.noticeTimer = setTimeout(() => this._showLoading(null), PhotoFrame.NOTICE_MS);
        }
    }

    _showControls(withCaption) {
        this.caption.classList.toggle('visible', withCaption && this.set !== null);
        this.buttons.classList.add('visible');
        clearTimeout(this.controlsTimer);
        this.controlsTimer = setTimeout(() => this._hideControls(), this.config.controlsSeconds * 1000);
    }

    /** A tap shows the caption and the buttons, the next tap hides them. */
    _toggleControls() {
        if (this.buttons.classList.contains('visible')) {
            this._hideControls();
        } else {
            this._showControls(true);
        }
    }

    _hideControls() {
        clearTimeout(this.controlsTimer);
        this.caption.classList.remove('visible');
        this.buttons.classList.remove('visible');
    }

    // ---------------------------------------------------------------------------------------------------------
    // Blocking: the photo on the screen is never shown again

    /** The photo on the screen: id and day key. */
    _currentPhoto() {
        return this.day !== null ? {id: this.day.currentId, day: this.day.key} : this._setPhoto(this.step);
    }

    /** 🚫 asks first; the slideshow stops while the question is open. */
    askBlock() {
        if (this.set === null) {
            return;
        }
        if (this.set.photos.length <= 1) {
            this._showLoading('Poslední fotku nelze zablokovat', true);
            return;
        }
        this.blockAsked = this._currentPhoto().id;
        clearTimeout(this.photoTimer);
        this.photoTimer = null;
        this._hideControls();
        this.confirm.hidden = false;
        clearTimeout(this.confirmTimer);
        this.confirmTimer = setTimeout(() => this._answerBlock(false), PhotoFrame.BLOCK_CONFIRM_MS);
    }

    /** Blocks the asked photo only when it is still on the screen, e.g. the day view did not leave meanwhile. */
    _answerBlock(confirmed) {
        const asked = this.blockAsked;
        this._closeConfirm();
        if (confirmed && asked === this._currentPhoto().id) {
            this.blockCurrent();
        } else {
            if (confirmed) {
                this._showLoading('Fotka se mezitím změnila, nic nezablokováno', true);
            }
            this._restartPhotoTimer();
        }
    }

    _closeConfirm() {
        clearTimeout(this.confirmTimer);
        this.confirmTimer = null;
        this.blockAsked = null;
        this.confirm.hidden = true;
    }

    _onConfirmButton(e) {
        const button = e.target.closest('button');
        if (button && this.blockAsked !== null) {
            this._answerBlock(button.dataset.action === 'confirm-block');
        }
    }

    /** Takes the photo on the screen out of the set and the day view at once and asks the server to block it. */
    blockCurrent() {
        if (this.set === null || this.set.photos.length <= 1) {
            return;
        }
        const day = this.day;
        const photo = this._currentPhoto();
        this.blocked.add(photo.id);
        this._removeFromSet(photo.id);
        if (day === null) {
            this._render();
            this._restartPhotoTimer();
        } else if (!this._removeFromDay(photo.id)) {
            this._leaveDay();
        }
        if (this.loading.hidden) {
            this._showLoading('Fotka zablokována', true);
        }
        const query = `key=${encodeURIComponent(photo.day)}&id=${encodeURIComponent(photo.id)}`;
        fetch(`${getBaseUrl()}/rest/photoframe/block?${query}`, {method: 'POST'})
            .then(response => {
                if (!response.ok) {
                    throw new Error(`status ${response.status}`);
                }
            })
            .catch(e => {
                console.error('Photo frame: block request failed', e);
                this._showLoading('Fotku se nepodařilo zablokovat', true);
            });
    }

    /** The photo after the removed one takes its place in the set. */
    _removeFromSet(id) {
        const index = this.set.photos.findIndex(photo => photo.id === id);
        if (index < 0) {
            return;
        }
        const current = this._photoIndex(this.step);
        this.set.photos.splice(index, 1);
        this.step = index < current ? current - 1 : current;
        this._writePosition();
    }

    /**
     * Takes the photo out of the day view and moves to the next one of the day.
     *
     * @return false when the day view cannot go on: its list is not loaded yet, or no photo is left
     */
    _removeFromDay(id) {
        const day = this.day;
        day.ready.delete(id);
        if (day.photos === null || day.index === null) {
            return false;
        }
        const index = day.photos.findIndex(photo => photo.id === id);
        if (index >= 0) {
            day.photos.splice(index, 1);
        }
        if (day.photos.length === 0) {
            return false;
        }
        // stands on the photo before the removed one and moves forward from there
        day.index = this._dayRing(Math.max(index, 0) - 1);
        day.currentId = day.photos[day.index].id;
        this._dayMove(1);
        this._render();
        return true;
    }

    // ---------------------------------------------------------------------------------------------------------
    // Download: a QR code with the link to the original of the photo on the screen, for a phone

    /** The photo is held on the screen: by the question of 🚫, the QR code or an unsaved rotation. */
    _isHeld() {
        return this.blockAsked !== null || this.shareAsked !== null || this.turning !== null;
    }

    /** 📲 asks the server for the link, which carries the numeric address of the server, and shows it as a QR code. */
    async share() {
        if (this.set === null || this._isHeld()) {
            return;
        }
        const photo = this._currentPhoto();
        this.shareAsked = photo.id;
        clearTimeout(this.photoTimer);
        this.photoTimer = null;
        if (this.day !== null) {
            clearTimeout(this.day.returnTimer);
            // a move still waiting for its photo would change the photo under the code
            this.day.pending = 0;
        }
        this._hideControls();
        clearTimeout(this.shareTimer);
        this.shareTimer = setTimeout(() => this._endShare(), this.config.shareSeconds * 1000);
        let url = null;
        try {
            const query = `key=${encodeURIComponent(photo.day)}&id=${encodeURIComponent(photo.id)}`;
            const response = await fetch(`${getBaseUrl()}/rest/photoframe/share?${query}`, {method: 'POST'});
            if (response.ok) {
                url = (await response.json()).url;
            } else {
                console.error(`Photo frame: share request failed with ${response.status}`);
            }
        } catch (e) {
            console.error('Photo frame: share request failed', e);
        }
        // closed meanwhile, e.g. the page was hidden
        if (this.shareAsked !== photo.id || !this.sharePanel.hidden) {
            return;
        }
        if (!url) {
            this._endShare();
            this._showLoading('Fotku nelze stáhnout', true);
            return;
        }
        const code = qrcode(0, 'M');
        code.addData(url);
        code.make();
        this.shareCode.innerHTML = code.createSvgTag(
            {cellSize: PhotoFrame.QR_CELL_PX, margin: 4 * PhotoFrame.QR_CELL_PX, scalable: true});
        this.sharePanel.hidden = false;
    }

    _closeShare() {
        clearTimeout(this.shareTimer);
        this.shareTimer = null;
        this.shareAsked = null;
        this.sharePanel.hidden = true;
        this.shareCode.textContent = '';
    }

    /** Closes the QR code and lets the photos go on. */
    _endShare() {
        this._closeShare();
        this._restartPhotoTimer();
        this._restartDayReturnTimer();
    }

    _onShareButton(e) {
        if (e.target.closest('button')) {
            this._endShare();
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Rotation: on the screen at once, in the original on the disk after the save button

    /** Turns the photo on the screen; the buttons change to save and cancel and stay. */
    turn(degrees) {
        if (this.set === null || this.blockAsked !== null || this.shareAsked !== null) {
            return;
        }
        if (this.turning === null) {
            const photo = this._currentPhoto();
            this.turning = {id: photo.id, day: photo.day, degrees: 0};
            clearTimeout(this.photoTimer);
            this.photoTimer = null;
            if (this.day !== null) {
                clearTimeout(this.day.returnTimer);
                // a move still waiting for its photo would change the photo
                this.day.pending = 0;
            }
            this._hideControls();
            this.root.classList.add('turning');
            this.buttons.classList.add('visible');
        }
        this.turning.degrees = (this.turning.degrees + degrees + 360) % 360;
        this._restartTurnTimer();
        this._applyTurns();
    }

    _restartTurnTimer() {
        clearTimeout(this.turnTimer);
        this.turnTimer = setTimeout(() => this._endTurn(false), PhotoFrame.TURN_CONFIRM_MS);
    }

    /** Drops the unsaved rotation. */
    _closeTurn() {
        if (this.turning === null) {
            return;
        }
        clearTimeout(this.turnTimer);
        this.turnTimer = null;
        this.turning = null;
        this._hideControls();
        this.root.classList.remove('turning');
        this._applyTurns();
    }

    /** Saves the rotation only when its photo is still on the screen. */
    _endTurn(save) {
        const turning = this.turning;
        if (save && turning.degrees !== 0) {
            if (turning.id === this._currentPhoto().id) {
                this._saveTurn(turning);
            } else {
                this._showLoading('Fotka se mezitím změnila, nic neotočeno', true);
            }
        }
        this._closeTurn();
        this._restartPhotoTimer();
        this._restartDayReturnTimer();
    }

    /** Turns the image elements by the rotations their images do not have yet. */
    _applyTurns() {
        for (const image of this.images) {
            const id = image.dataset.photo;
            const saved = this.turned.has(id) ? this.turned.get(id).degrees : 0;
            const unsaved = this.turning !== null && this.turning.id === id ? this.turning.degrees : 0;
            const degrees = (saved + unsaved) % 360;
            image.style.transform = degrees === 0 ? '' : `rotate(${degrees}deg)`;
            image.classList.toggle('sideways', degrees % 180 !== 0);
        }
    }

    /**
     * Sends the rotation to the server. The image stays turned by the page until the server has the rotated one,
     * which can take half a minute when the photo disk is spun down.
     */
    async _saveTurn({id, day, degrees}) {
        const turned = this.turned.get(id) || {degrees: 0, inFlight: 0};
        this.turned.set(id, turned);
        turned.degrees = (turned.degrees + degrees) % 360;
        turned.inFlight++;
        const before = (this._shownRecord(id) || {}).o;
        let outcome = await this._sendTurn(id, day, degrees);
        if (outcome === 'unknown' && await this._awaitTurned(id, day, before)) {
            outcome = 'done';
        }
        if (outcome !== 'done') {
            turned.degrees = (turned.degrees - degrees + 360) % 360;
            this._showFailure(PhotoFrame.TURN_FAILURES[outcome] || PhotoFrame.TURN_FAILURES.unknown);
        }
        turned.inFlight--;
        // the last one of more rotations of the photo takes over what the server has, also after a failure
        if (turned.inFlight === 0) {
            const record = await this._loadTurned(id, day);
            if (turned.inFlight > 0 || this.turned.get(id) !== turned) {
                return;
            }
            if (record) {
                const photos = this.set.photos.filter(photo => photo.id === id);
                if (this.day !== null && this.day.ready.has(id)) {
                    photos.push(this.day.ready.get(id));
                }
                photos.forEach(photo => PhotoFrame._copyTurn(record, photo));
            }
        }
        if (turned.inFlight === 0) {
            this.turned.delete(id);
            this._render();
        }
        this._applyTurns();
    }

    _showFailure(text) {
        clearTimeout(this.failureTimer);
        this.failure.textContent = text;
        this.failure.hidden = false;
        this.failureTimer = setTimeout(() => this.failure.hidden = true, PhotoFrame.FAILURE_MS);
    }

    /** The record of the photo that the page shows: the one of the day view, or of the set. */
    _shownRecord(id) {
        if (this.day !== null && this.day.ready.has(id)) {
            return this.day.ready.get(id);
        }
        return this.set.photos.find(photo => photo.id === id);
    }

    /**
     * @return 'done'; 'failed' when the original is as it was; 'not_shown' when the original is rotated, but the
     * photo of the frame is not; 'unknown' when the server may have rotated it, but its answer is lost
     */
    async _sendTurn(id, day, degrees) {
        const url = `${getBaseUrl()}/rest/photoframe/rotate`;
        let ticket;
        try {
            const query = `key=${encodeURIComponent(day)}&id=${encodeURIComponent(id)}&degrees=${degrees}`;
            const response = await fetch(`${url}?${query}`, {method: 'POST'});
            if (!response.ok) {
                console.error(`Photo frame: rotate request failed with ${response.status}`);
                return 'failed';
            }
            ticket = (await response.json()).ticket;
        } catch (e) {
            console.error('Photo frame: rotate request failed', e);
            return 'unknown';
        }
        for (;;) {
            await PhotoFrame._sleep(PhotoFrame.TURN_POLL_MS);
            try {
                const response = await fetch(`${url}?ticket=${ticket}`, {cache: 'no-cache'});
                if (response.status === 404) {
                    console.error('Photo frame: the server does not know the rotation any more');
                    return 'unknown';
                }
                const state = response.ok ? (await response.json()).state : 'running';
                if (state !== 'running') {
                    return state;
                }
            } catch (e) {
                console.error('Photo frame: rotation state request failed', e);
            }
        }
    }

    /** Waits for the photo of the server to get another orientation. @return false when it did not in time */
    async _awaitTurned(id, day, before) {
        const deadline = Date.now() + PhotoFrame.TURN_UNKNOWN_MS;
        while (Date.now() < deadline) {
            await PhotoFrame._sleep(PhotoFrame.TURN_POLL_MS);
            const record = await this._fetchRecord(id, day);
            if (record && record.o !== before) {
                return true;
            }
        }
        return false;
    }

    /** The ready record of the photo on the server; null when it has none, undefined when the request failed. */
    async _fetchRecord(id, day) {
        try {
            const response = await fetch(`${getBaseUrl()}/rest/photoframe/day?key=${encodeURIComponent(day)}`,
                {cache: 'no-cache'});
            if (response.ok) {
                return (await response.json()).ready.filter(r => r.id === id && !r.failed).pop() || null;
            }
        } catch (e) {
            console.error('Photo frame: request of the rotated photo failed', e);
        }
        return undefined;
    }

    /** The record of the photo after its rotation, with its image in the browser cache; null when there is none. */
    async _loadTurned(id, day) {
        for (;;) {
            const record = await this._fetchRecord(id, day);
            if (record) {
                const image = new Image();
                image.src = PhotoFrame.photoUrl({...record, day});
                await image.decode().catch(e => console.error('Photo frame: rotated photo not loaded', e));
            }
            if (record !== undefined) {
                return record;
            }
            await PhotoFrame._sleep(PhotoFrame.TURN_POLL_MS);
        }
    }

    /** Rotations that this page does not know, e.g. it was loaded again before one was written. */
    _takeOverTurns(set) {
        const loaded = new Map(set.photos.map(photo => [photo.id, photo]));
        for (const photo of this.set.photos) {
            if (loaded.has(photo.id) && !this.turned.has(photo.id)) {
                PhotoFrame._copyTurn(loaded.get(photo.id), photo);
            }
        }
    }

    static _copyTurn(from, to) {
        to.w = from.w;
        to.h = from.h;
        to.o = from.o;
    }

    static _sleep(ms) {
        return new Promise(resolve => setTimeout(resolve, ms));
    }

    // ---------------------------------------------------------------------------------------------------------
    // Day view: photoFrame.py resizes batches around the viewer; the page shows what is ready

    /** Opens the day of the current photo of the set; that photo is already resized, so it stays on the screen. */
    enterDay() {
        if (this.set === null || this.day !== null) {
            return;
        }
        const photo = this._setPhoto(this.step);
        this.day = {
            key: photo.day,
            photos: null,           // day.json: id, time, folder in the order of the day
            ready: new Map([[photo.id, photo]]),
            failed: new Set(),
            skipped: new Set(),     // not made by a finished batch, e.g. the file is gone; stepped over in this visit
            batchStart: null,       // photo the running batch starts at
            index: null,            // position in photos, once known
            currentId: photo.id,
            entry: photo,
            slot: this.step,
            running: false,
            pending: 0,             // a move waiting for its photo
            requested: new Set(),
            pollTimer: null,
            returnTimer: null,
        };
        clearTimeout(this.photoTimer);
        this.photoTimer = null;
        this.root.classList.add('in-day');
        this._restartDayReturnTimer();
        this._render();
        this._requestBatch('both', photo.id);
    }

    /** Back to the random slideshow at its stored position. */
    _leaveDay(render = true) {
        if (this.day === null) {
            return;
        }
        clearTimeout(this.day.pollTimer);
        clearTimeout(this.day.returnTimer);
        this._closeShare();
        this._closeTurn();
        this.day = null;
        this.root.classList.remove('in-day');
        this._showLoading(null);
        if (render) {
            this._render();
            this._restartPhotoTimer();
        }
    }

    _restartDayReturnTimer() {
        if (this.day !== null) {
            clearTimeout(this.day.returnTimer);
            // the QR code and an unsaved rotation keep the photo of the day on the screen
            if (this.shareAsked === null && this.turning === null) {
                this.day.returnTimer = setTimeout(() => this._leaveDay(), this.config.dayReturnSeconds * 1000);
            }
        }
    }

    /** Asks for a batch once per direction and photo. @return true when it was asked for */
    _requestBatch(direction, fromId) {
        const day = this.day;
        const request = `${direction}:${fromId}`;
        if (day.requested.has(request)) {
            return false;
        }
        day.requested.add(request);
        day.running = true;
        day.batchStart = fromId;
        const query = `key=${encodeURIComponent(day.key)}&from=${encodeURIComponent(fromId)}&dir=${direction}`;
        fetch(`${getBaseUrl()}/rest/photoframe/day/prepare?${query}`, {method: 'POST'})
            .then(response => {
                if (!response.ok) {
                    console.error(`Photo frame: day batch request failed with ${response.status}`);
                }
            })
            .catch(e => console.error('Photo frame: day batch request failed', e))
            .finally(() => {
                if (this.day === day) {
                    this._pollDay();
                }
            });
        return true;
    }

    async _pollDay() {
        if (this.paused) {
            return;
        }
        const day = this.day;
        clearTimeout(day.pollTimer);
        let status = null;
        try {
            const response = await fetch(`${getBaseUrl()}/rest/photoframe/day?key=${encodeURIComponent(day.key)}`,
                {cache: 'no-cache'});
            if (response.ok) {
                status = await response.json();
            } else {
                console.error(`Photo frame: day request failed with ${response.status}`);
            }
        } catch (e) {
            console.error('Photo frame: day request failed', e);
        }
        if (this.day !== day || this.paused) {
            return;
        }
        if (status !== null) {
            if (status.day && Array.isArray(status.day.photos)) {
                day.photos = status.day.photos.filter(photo => !this.blocked.has(photo.id));
            }
            for (const record of status.ready) {
                if (record.failed) {
                    day.failed.add(record.id);
                } else if (!(this.turned.has(record.id) && day.ready.has(record.id))) {
                    // the record of a photo being rotated changes together with its image, see _saveTurn()
                    // a later line wins: a photo that failed earlier was resized by a new try
                    day.ready.set(record.id, record);
                    day.failed.delete(record.id);
                    day.skipped.delete(record.id);
                }
            }
            day.running = status.running;
            if (!day.running && day.batchStart !== null) {
                if (!day.ready.has(day.batchStart) && !day.failed.has(day.batchStart)) {
                    day.skipped.add(day.batchStart);
                }
                day.batchStart = null;
            }
        }
        // an unreachable server counts as still running, so the view keeps asking
        if (day.running || status === null) {
            day.pollTimer = setTimeout(() => this._pollDay(), PhotoFrame.DAY_POLL_MS);
        }
        this._dayUpdated();
    }

    _dayUpdated() {
        const day = this.day;
        if (day.photos === null) {
            if (!day.running) {
                day.pending = 0;
                this._showLoading('Den se nepodařilo načíst', true);
            }
            return;
        }
        if (day.photos.length === 0) {
            this._leaveDay();
            return;
        }
        if (day.index === null) {
            day.index = day.photos.findIndex(photo => photo.id === day.currentId);
            if (day.index < 0) {
                // the photo is not in the day any more, e.g. moved since the night
                day.index = 0;
                day.currentId = day.photos[0].id;
                if (this.turning !== null) {
                    this._endTurn(false);
                }
            }
        }
        if (day.pending !== 0) {
            this._dayMove(day.pending);
            return;
        }
        this._render();
        this._dayRefill();
    }

    /** Failed in the script, or skipped here: the day view steps over it. */
    _isBroken(photo) {
        return this.day.failed.has(photo.id) || this.day.skipped.has(photo.id);
    }

    _isSettled(photo) {
        return this.day.ready.has(photo.id) || this._isBroken(photo);
    }

    /** The day as a ring: the photo after the last one is the first one. */
    _dayRing(index) {
        const count = this.day.photos.length;
        return ((index % count) + count) % count;
    }

    /** Index of the next photo in the direction, around the end, that is not broken, or null. */
    _dayNeighbour(delta) {
        const day = this.day;
        for (let distance = 1; distance < day.photos.length; distance++) {
            const i = this._dayRing(day.index + delta * distance);
            if (!this._isBroken(day.photos[i])) {
                return i;
            }
        }
        return null;
    }

    _dayMove(delta) {
        const day = this.day;
        if (day.photos === null) {
            day.pending = delta;
            this._showLoading('Načítám…');
            return;
        }
        const target = this._dayNeighbour(delta);
        if (target === null) {
            day.pending = 0;
            this._showLoading('Jediná fotka dne', true);
            return;
        }
        if (!day.ready.has(day.photos[target].id)) {
            day.pending = delta;
            // the target can be further than the refill distance, behind a run of broken photos
            if (!day.running) {
                this._requestBatch(delta > 0 ? 'forward' : 'backward', day.photos[target].id);
            }
            if (day.running) {
                this._showLoading('Načítám…');
            } else {
                day.pending = 0;
                this._showLoading('Fotku se nepodařilo načíst', true);
            }
            return;
        }
        const wrapped = delta > 0 ? target < day.index : target > day.index;
        day.pending = 0;
        day.index = target;
        day.currentId = day.photos[target].id;
        day.slot += delta;
        if (wrapped) {
            this._showLoading(delta > 0 ? 'První fotka dne' : 'Poslední fotka dne', true);
        } else {
            this._showLoading(null);
        }
        this._render();
        this._dayRefill();
    }

    /**
     * Asks for the next batch when the viewer gets close to the first photo around the ring that is neither ready
     * nor failed. The batch starts at that photo; a batch of the script stops at the end of the day, so the next
     * one starts at the other end.
     */
    _dayRefill() {
        const day = this.day;
        if (day.running || day.photos === null) {
            return;
        }
        const limit = this.config.dayRefillDistance;
        for (const [delta, direction] of [[1, 'forward'], [-1, 'backward']]) {
            let distance = 1;
            while (distance < day.photos.length
                && this._isSettled(day.photos[this._dayRing(day.index + delta * distance)])) {
                distance++;
            }
            if (distance < day.photos.length && distance <= limit
                && this._requestBatch(direction, day.photos[this._dayRing(day.index + delta * distance)].id)) {
                return;
            }
        }
    }

    /** The photo at the index of the day view with its ready record, in the form of a set photo. */
    _dayPhoto(index) {
        const day = this.day;
        if (index === null) {
            return null;
        }
        const listed = day.photos[index];
        const ready = day.ready.get(listed.id);
        if (!ready) {
            return null;
        }
        return {
            id: listed.id, day: day.key, time: listed.time || ready.time || ready.taken,
            folder: listed.folder || ready.folder, location: ready.location, o: ready.o,
        };
    }

    _renderDay() {
        const day = this.day;
        if (day.index === null) {
            this._renderPhotos(day.slot, null, day.entry, null);
            this.caption.textContent = PhotoFrame.captionText(day.entry);
            return;
        }
        const current = this._dayPhoto(day.index);
        if (current === null) {
            return;
        }
        this._renderPhotos(day.slot, this._dayPhoto(this._dayNeighbour(-1)), current,
            this._dayPhoto(this._dayNeighbour(1)));
        this.caption.textContent = `${PhotoFrame.captionText(current)} · ${day.index + 1} / ${day.photos.length}`;
    }

    // ---------------------------------------------------------------------------------------------------------
    // Input

    _onPointerDown(e) {
        this._restartDayReturnTimer();
        if (this.turning !== null) {
            this._restartTurnTimer();
        }
        // a touch beside the QR code closes it
        if (this.shareAsked !== null && !e.target.closest('.share')) {
            this._endShare();
            this.gesture = null;
            return;
        }
        // no gesture while a panel is open: its photo stays on the screen
        if (e.target.closest('button') || e.clientY < PhotoFrame.TOP_EDGE_PX || this._isHeld()) {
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
            this._toggleControls();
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
            case 'day':
                this.enterDay();
                break;
            case 'random':
                this._leaveDay();
                break;
            case 'block':
                this.askBlock();
                return;
            case 'share':
                this.share();
                return;
            case 'turn-left':
                this.turn(-90);
                return;
            case 'turn-right':
                this.turn(90);
                return;
            case 'save-turn':
            case 'cancel-turn':
                if (this.turning !== null) {
                    this._endTurn(button.dataset.action === 'save-turn');
                }
                return;
            case 'home':
                this.onExit();
                return;
            case 'camera':
                this.onCamera();
                return;
        }
        this._showControls(this.caption.classList.contains('visible'));
    }

    // keys for a desktop browser
    _onKey(e) {
        if (!this.shown || this.paused) {
            return;
        }
        this._restartDayReturnTimer();
        if (this.blockAsked !== null) {
            if (e.key === 'Enter' || e.key === 'Escape') {
                this._answerBlock(e.key === 'Enter');
            }
            return;
        }
        if (this.shareAsked !== null) {
            if (e.key === 'Enter' || e.key === 'Escape') {
                this._endShare();
            }
            return;
        }
        if (e.key === 'l' || e.key === 'r') {
            this.turn(e.key === 'l' ? -90 : 90);
            return;
        }
        if (this.turning !== null) {
            if (e.key === 'Enter' || e.key === 'Escape') {
                this._endTurn(e.key === 'Enter');
            }
            return;
        }
        if (e.key === 'ArrowLeft') {
            this.move(-1);
        } else if (e.key === 'ArrowRight') {
            this.move(1);
        } else if (e.key === 'Escape') {
            this.onExit();
        } else if (e.key === ' ') {
            this._toggleControls();
        } else if (e.key === 'q') {
            this.share();
        } else if (e.key === 'd') {
            if (this.day === null) {
                this.enterDay();
            } else {
                this._leaveDay();
            }
        }
    }
}
