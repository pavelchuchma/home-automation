// landscape layout: all floors side by side fitted to the window height, tools and widgets in columns
let wideView = false;
// page margins above and below the plan in the wide view
const PLAN_VERTICAL_MARGIN = 16;
// shown floors, each {floor, svg, image, items}
let plans = [];
let status;
let toolbar;
let floorImages = [];

const DOOR_CAMERA_PATH = '/rest/doorcamera';
// the relay only: the door opener of /rest/doorcamera also shows the camera on the wall tablet
const DOOR_OPENER_PATH = '/rest/servletActions/action?id=openDoor&action=perform';
// the camera view closes after this time without a touch
const CAMERA_SECONDS = 60;
const CAMERA_ACTIVITY_EVENTS = ['pointerdown', 'keydown', 'wheel', 'touchstart'];
// path of the camera stream; null = home-controller has no door camera
let cameraStreamUrl = null;
let doorCamera = null;
let cameraShown = false;
let cameraTimer = null;

window.onload = function () {
    try {
        wideView = isWideViewAllowed() && window.innerWidth > window.innerHeight;
        document.body.classList.toggle('wide', wideView);
        toolbar = new Toolbar('toolsContainer', wideView);
        toolbar.createMenuIcon('/nodes');

        const loaded = [];
        for (const imageSrc of getFloorImages()) {
            const img = new Image();
            loaded.push(new Promise(resolve => img.onload = resolve));
            img.src = imageSrc;
            floorImages.push(img);
        }
        // the default view shows one floor and switches it by the stairs
        const floors = wideView ? [...floorImages.keys()] : [0];
        Promise.all(floors.map(floor => loaded[floor])).then(() => onLoadContinue(floors));
    } catch (e) {
        printException(e);
    }
};

function createPlan(floor) {
    const floorImage = floorImages[floor];
    const width = floorImage.naturalWidth;
    const height = floorImage.naturalHeight;
    // never above the natural image size: fits the window height in the wide view, the width left next to the
    // toolbar otherwise
    const fitWidth = wideView
        ? `calc((100vh - ${PLAN_VERTICAL_MARGIN}px) * ${width / height})`
        : 'calc(100vw - 150px)';
    const svg = SVG().addTo('#planContainer').viewbox(0, 0, width, height)
        .css('width', `min(${width}px, ${fitWidth})`);
    svg.addClass('floorPlan');
    const plan = {floor, svg, image: svg.image(floorImage.src).size(width, height), items: svg.group()};
    svg.on('click', event => onPlanClick(event, plan));
    return plan;
}

function onLoadContinue(floors) {
    try {
        plans = floors.map(floor => createPlan(floor));

        const widgetTable = document.getElementById(wideView ? 'widgetTable' : 'toolbarTable');
        const additionalToolbars = getAdditionalToolbars();
        for (const additionalToolbar of additionalToolbars) {
            let tr = document.createElement('tr');
            let td = document.createElement('td');
            widgetTable.appendChild(tr).appendChild(td)
            td.id = 'td-' + additionalToolbar.canvasId;
            additionalToolbar.onCanvasCreated();
        }
        addTabletButtons(widgetTable);
        findDoorCamera();

        status = new Status('/rest/all/status', 750, function () {
            drawItems();
        }, getComponents().concat(additionalToolbars), getBaseUrl());
        status.startRefresh();
    } catch (e) {
        printException(e);
    }
}

/**
 * Photo frame and door camera buttons below the widgets. The photo frame one is visible only in the wall tablet
 * shell (see tablet.js), which also has the camera view there; elsewhere the page shows its own camera view.
 */
function addTabletButtons(table) {
    const buttons = table.appendChild(document.createElement('tr')).appendChild(document.createElement('td'))
        .appendChild(document.createElement('div'));
    buttons.className = 'tabletButtons';
    const definitions = [
        {action: 'frame', label: '\u{1F4F7}', title: 'Fotky', run: shell => shell?.showFrame()},
        {action: 'camera', label: '\u{1F3A5}', title: 'Kamera u dveří',
            run: shell => (shell !== undefined) ? shell.openCamera() : openCamera()},
    ];
    for (const definition of definitions) {
        const button = buttons.appendChild(document.createElement('button'));
        button.type = 'button';
        button.dataset.action = definition.action;
        button.title = definition.title;
        button.textContent = definition.label;
        button.addEventListener('click', () => definition.run(window.parent.tabletShell));
    }
}

/** Shows the camera button when home-controller has a door camera. */
async function findDoorCamera() {
    try {
        // without a door camera the request is redirected to the default page
        const response = await fetch(getBaseUrl() + DOOR_CAMERA_PATH, {cache: 'no-cache', redirect: 'manual'});
        if (!response.ok) {
            return;
        }
        const state = await response.json();
        if (state.streamUrl) {
            cameraStreamUrl = state.streamUrl;
            document.body.classList.add('has-camera');
        }
    } catch (e) {
        console.warn('Door camera request failed', e);
    }
}

/** The camera view of the page, on demand only: nothing here follows the door bell. */
function openCamera() {
    if (cameraStreamUrl === null || cameraShown) {
        return;
    }
    if (doorCamera === null) {
        doorCamera = new DoorCamera(document.getElementById('doorCamera'), {onHome: closeCamera, onOpen: openDoor});
        CAMERA_ACTIVITY_EVENTS.forEach(type => document.addEventListener(type, restartCameraTimer, {passive: true}));
        // a page nobody looks at takes no stream
        document.addEventListener('visibilitychange', () => {
            if (document.hidden && cameraShown) {
                closeCamera();
            }
        });
    }
    cameraShown = true;
    status.pause();
    doorCamera.show(cameraStreamUrl);
    restartCameraTimer();
}

function closeCamera() {
    cameraShown = false;
    clearTimeout(cameraTimer);
    doorCamera.hide();
    status.resume();
}

function restartCameraTimer() {
    clearTimeout(cameraTimer);
    if (cameraShown) {
        cameraTimer = setTimeout(closeCamera, CAMERA_SECONDS * 1000);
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

// with all floors shown there is nothing to switch by the stairs
function isHidden(item) {
    return wideView && item instanceof StairsItem;
}

function drawItems() {
    plans.forEach(plan => plan.items.clear());
    for (const item of status.components) {
        // items without a floor draw themselves outside the plan, once
        const plan = (item.floor < 0) ? plans[0] : plans.find(p => p.floor === item.floor);
        if (plan !== undefined && !isHidden(item)) {
            try {
                item.draw(plan.items);
            } catch (e) {
                printException(e);
            }
        }
    }
}

function onPlanClick(event, plan) {
    // plan coordinates of the click, independent of which SVG element was hit
    const point = plan.svg.point(event.clientX, event.clientY);

    let selectedToolbar = toolbar.getCurrent();
    const item = findNearestItem(point.x, point.y, plan.floor, status.componentMap.values(),
        item => selectedToolbar.isApplicable(item) && !isHidden(item));
    if (item === undefined) {
        return;
    }

    if (item instanceof StairsItem) {
        plan.floor = item.targetFloor;
        plan.image.load(floorImages[plan.floor].src);
        drawItems();
        return;
    }
    // console.log(`new LouversItem('lv', ${Math.round(point.x)}, ${Math.round(point.y)}, ${plan.floor}),`);
    // return;

    item.doAction(selectedToolbar.onClickAction);
    item.afterAction(plan.items);
}

function findNearestItem(x, y, floor, items, filter) {
    function computeDistance(x1, y1, x2, y2) {
        return Math.sqrt((x1 - x2) * (x1 - x2) + (y1 - y2) * (y1 - y2));
    }

    let result;
    let resDist = Number.MAX_SAFE_INTEGER;
    for (const item of items) {
        if ((item.floor === floor || item.floor < 0) && (filter === undefined || filter(item))) {
            const dist = computeDistance(x, y, item.x, item.y);
            if (dist < resDist) {
                resDist = dist;
                result = item;
            }
        }
    }
    return result;
}
