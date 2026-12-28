// landscape layout: all floors and the tools side by side fitted to the window height, the widgets in columns
// enlarged to fill the rest of the window
let wideView = false;
// page margins above and below the content in the wide view
const WIDE_VERTICAL_MARGIN = 16;
// size of a widget, see AdditionalSvgToolItem, and of the tablet buttons, see floorPlan.css
const WIDGET_WIDTH = 110;
const TABLET_BUTTONS_HEIGHT = 50;
// the widgets of the wide view are never enlarged above this
const WIDGET_MAX_SCALE = 2.5;
// wide view: heights of the widgets and the tablet buttons at their own size, by column
let widgetColumnHeights = [];
// shown floors, each {floor, svg, image, items}
let plans = [];
let status;
let toolbar;
let floorImages = [];

const DOOR_CAMERA_PATH = '/rest/doorcamera';
// the door camera as a page of its own, see camera.js
const CAMERA_PAGE_PATH = '/camera';

window.onload = function () {
    try {
        wideView = isWideViewAllowed() && window.innerWidth > window.innerHeight;
        document.body.classList.toggle('wide', wideView);
        toolbar = new Toolbar('toolsContainer');
        toolbar.createMenuIcon('/nodes');
        if (wideView) {
            fitToWindowHeight(toolbar.svg, toolbar.width, toolbar.height);
        }

        const loaded = [];
        for (const imageSrc of getFloorImages()) {
            const img = new Image();
            loaded.push(new Promise(resolve => img.onload = resolve));
            img.src = imageSrc;
            floorImages.push(img);
        }
        // the default view shows one floor and switches it by the stairs
        const floors = wideView ? [...floorImages.keys()] : [0];
        Promise.all(floors.map(floor => loaded[floor])).then(whenLaidOut).then(() => onLoadContinue(floors));
    } catch (e) {
        printException(e);
    }
};

/**
 * Resolves once the page has a layout. The tablet shell can hide the console while it loads, and a hidden page
 * has no sizes to measure: texts would be misplaced and the widgets scaled wrong.
 */
function whenLaidOut() {
    if (document.body.clientWidth > 0) {
        return Promise.resolve();
    }
    return new Promise(resolve => {
        const observer = new ResizeObserver(() => {
            if (document.body.clientWidth > 0) {
                observer.disconnect();
                resolve();
            }
        });
        observer.observe(document.body);
    });
}

/** Wide view: shrinks an SVG of the given size to the window height; it never grows above that size. */
function fitToWindowHeight(svg, width, height) {
    svg.css('width', `min(${width}px, calc((100vh - ${WIDE_VERTICAL_MARGIN}px) * ${width / height}))`);
}

function createPlan(floor) {
    const floorImage = floorImages[floor];
    const width = floorImage.naturalWidth;
    const height = floorImage.naturalHeight;
    const svg = SVG().addTo('#planContainer').viewbox(0, 0, width, height);
    if (wideView) {
        fitToWindowHeight(svg, width, height);
    } else {
        // never above the natural image size: fits the width left next to the toolbar
        svg.css('width', `min(${width}px, calc(100vw - 150px))`);
    }
    svg.addClass('floorPlan');
    const plan = {floor, svg, image: svg.image(floorImage.src).size(width, height), items: svg.group()};
    svg.on('click', event => onPlanClick(event, plan));
    return plan;
}

function onLoadContinue(floors) {
    try {
        plans = floors.map(floor => createPlan(floor));

        const additionalToolbars = getAdditionalToolbars();
        createWidgets(additionalToolbars);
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
 * Widgets and the tablet buttons below them: in rows below the tools, or in the wide view in the columns given by
 * the configuration, next to the tools.
 */
function createWidgets(widgets) {
    if (!wideView) {
        const table = document.getElementById('toolbarTable');
        const addRow = () => table.appendChild(document.createElement('tr')).appendChild(document.createElement('td'));
        for (const widget of widgets) {
            addRow().id = 'td-' + widget.canvasId;
            widget.onCanvasCreated();
        }
        addTabletButtons(addRow());
        return;
    }

    const columnIds = getWideWidgetColumns();
    const columns = columnIds.map(ids => ids.map(id => widgets.find(widget => widget.id === id))
        .filter(widget => widget !== undefined));
    columns.at(-1).push(...widgets.filter(widget => !columns.flat().includes(widget)));

    widgetColumnHeights = [];
    for (const columnWidgets of columns) {
        const column = document.getElementById('widgetColumns').appendChild(document.createElement('div'));
        column.className = 'widgetColumn';
        for (const widget of columnWidgets) {
            column.appendChild(document.createElement('div')).id = 'td-' + widget.canvasId;
            widget.onCanvasCreated();
        }
        widgetColumnHeights.push(columnWidgets.map(widget => widget.canvasHeight));
    }
    addTabletButtons(document.querySelector('.widgetColumn:last-child'));
    widgetColumnHeights.at(-1).push(TABLET_BUTTONS_HEIGHT);

    layoutWidgets();
    window.addEventListener('resize', layoutWidgets);
    // a console resized while the tablet shell hides it is laid out when it is shown again
    new ResizeObserver(layoutWidgets).observe(document.body);
}

/**
 * Wide view: enlarges the widgets to fill the room right of the tools, as far as every column fits the window
 * height. They never get smaller than their own size.
 */
function layoutWidgets() {
    if (document.body.clientWidth === 0) {
        // hidden by the tablet shell, nothing to measure
        return;
    }
    const gap = parseFloat(getComputedStyle(document.body).getPropertyValue('--gap'));
    const columnCount = widgetColumnHeights.length;
    // right of the tools: a gap, the columns with gaps between them, the page margin
    const freeWidth = window.innerWidth - document.getElementById('toolsContainer').getBoundingClientRect().right
        - 2 * gap;
    const freeHeight = window.innerHeight - WIDE_VERTICAL_MARGIN;

    let scale = Math.min(WIDGET_MAX_SCALE, (freeWidth - (columnCount - 1) * gap) / (columnCount * WIDGET_WIDTH));
    for (const heights of widgetColumnHeights) {
        const height = heights.reduce((sum, h) => sum + h, 0);
        scale = Math.min(scale, (freeHeight - (heights.length - 1) * gap) / height);
    }
    document.body.style.setProperty('--widget-scale', Math.max(1, scale));
}

/**
 * Photo frame and door camera buttons below the widgets. The photo frame one is visible only in the wall tablet
 * shell (see tablet.js), which also has the camera view there; elsewhere the camera button goes to the camera page.
 */
function addTabletButtons(parent) {
    const buttons = parent.appendChild(document.createElement('div'));
    buttons.className = 'tabletButtons';
    const definitions = [
        {action: 'frame', label: '\u{1F4F7}', title: 'Fotky', run: shell => shell?.showFrame()},
        {action: 'camera', label: '\u{1F3A5}', title: 'Kamera u dveří',
            run: shell => (shell !== undefined) ? shell.openCamera() : location.assign(CAMERA_PAGE_PATH)},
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
            document.body.classList.add('has-camera');
        }
    } catch (e) {
        console.warn('Door camera request failed', e);
    }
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
    // an item with a hit area acts only on a click into it; a click next to it does nothing
    if (item === undefined || (item.isHit !== undefined && !item.isHit(point.x, point.y))) {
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
