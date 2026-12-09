'use strict';

const PHASE_WARN_RATIO = 0.8;
// used while the inverter reports no grid voltage, e.g. in Idle mode
const NOMINAL_PHASE_VOLTAGE = 230;
const MANUAL_MODE_LABELS = {Stop: 'Stop', ForceCharge: 'Force charge', ForceDischarge: 'Force discharge'};
// VPP (remote control) modes, see doc/inverter/solax_vpp_protocol.md
const VPP_MODE_LABELS = {
    1: 'Power control', 2: 'Energy target', 3: 'SoC target', 4: 'Push power', 5: 'Battery idle',
    6: 'Self-consume', 7: 'Self-consume, charge only', 8: 'PV and battery', 9: 'PV and battery to SoC',
    11: 'Max input', 12: 'Max output',
};
// features of InverterManager that can hold the battery through a VPP mode
const BATTERY_OWNER_LABELS = {RESERVE: 'High tariff reserve', FORCE_DISCHARGE: 'Force discharge', FORCE_CHARGE: 'Force charge'};

const FORCE_CHARGE_KEY = 'forceCharge';
// dialog keys written to the inverter by the REST action, see InverterHandler; the rest are options
const INVERTER_DEVICE_KEYS = ['pgridBias', FORCE_CHARGE_KEY];

/**
 * The force charge switch is on while the server has a deadline stored.
 */
function forceChargeIsOn(item) {
    return !!item.forceCharge && item.forceCharge.until > 0;
}

const INVERTER_STORE = {
    load: (keys, item) => SettingsSheet.OPTIONS_STORE.load(keys.filter(k => !INVERTER_DEVICE_KEYS.includes(k)))
        .then(values => ({...values, pgridBias: String(item.pgridBias !== 'Disable'),
            [FORCE_CHARGE_KEY]: String(forceChargeIsOn(item))})),
    // the options first: the force charge takes the high tariff and the target from the saved ones
    save: (changes, item) => {
        const device = {};
        const options = {};
        Object.entries(changes).forEach(([k, v]) => (INVERTER_DEVICE_KEYS.includes(k) ? device : options)[k] = v);
        if (device[FORCE_CHARGE_KEY] !== undefined) device[FORCE_CHARGE_KEY] = device[FORCE_CHARGE_KEY] === 'true' ? 'on' : 'off';
        return Promise.resolve(Object.keys(options).length ? SettingsSheet.OPTIONS_STORE.save(options) : null)
            .then(() => Object.keys(device).length
                ? fetch(`${getBaseUrl()}/rest/inverter/action?id=${item.id}&${new URLSearchParams(device)}`)
                    .then(SettingsSheet.checkResponse) : null);
    },
};

const MIN_SOC_KEY = 'inverter.manager.minimal.soc';
const RESERVE_KEY = 'inverter.manager.high.tariff.battery.reserve';

/**
 * Minimal SoC plus the reserve is the SoC kept outside high tariff, so the sum is at most 100 %:
 * raising one of them lowers the other once the sum reaches it.
 */
function limitSocSum(state, key) {
    const other = key === MIN_SOC_KEY ? RESERVE_KEY : key === RESERVE_KEY ? MIN_SOC_KEY : null;
    if (!other) {
        return [];
    }
    const max = 100 - Number(state[key]);
    if (Number(state[other]) <= max) {
        return [];
    }
    state[other] = String(max);
    return [other];
}

// needsExport: offered only where the deployment may feed the grid, see inverterSettings()
// stepper limits follow the validation in InverterManager
const INVERTER_SETTINGS = {
    title: 'Inverter',
    store: INVERTER_STORE,
    adjust: limitSocSum,
    // the switch follows the server, which turns it off at the deadline
    sync: item => ({[FORCE_CHARGE_KEY]: String(forceChargeIsOn(item))}),
    details: {optionKeys: ['inverter.phase.breaker.amps'], render: inverterDetailsHtml},
    // the price chart shows the ranges instead of the timeline
    timeline: false,
    live: {render: inverterPriceLiveHtml, bind: bindInverterPriceLive},
    lanes: [
        {key: 'inverter.manager.high.tariff.times', label: 'High tariff', color: '#c0392b'},
        {key: 'inverter.manager.export.priority.times', label: 'Feed-in priority', color: '#2e6fb7', needsExport: true},
    ],
    groups: [
        {title: 'Battery', fields: [
            {type: 'stepper', key: MIN_SOC_KEY, label: 'Minimal SoC', hint: 'Battery never discharges below this',
                step: 5, min: 10, max: 100, unit: '%'},
        ]},
        {title: 'High tariff', fields: [
            {type: 'ranges', key: 'inverter.manager.high.tariff.times',
                emptyHint: 'No ranges, so the reserve below is kept all day.'},
            {type: 'stepper', key: RESERVE_KEY, label: 'Reserve',
                hint: 'Battery kept for the high tariff hours', step: 5, min: 0, max: 90, unit: '%'},
        ]},
        // right after High tariff, whose minimal SoC and reserve make the target
        {title: 'Force charge', toggle: FORCE_CHARGE_KEY, needsForceCharge: true, hint: forceChargeGroupHint,
            toggleEnabledIf: (state, item) => state[FORCE_CHARGE_KEY] === 'true' || !item.forceCharge.blocked, fields: [
                {type: 'custom', key: 'forceCharge.plan', render: forceChargeTilesHtml},
            ]},
        {title: 'Feed-in priority timer', toggle: 'inverter.manager.export.priority.timer.enabled', needsExport: true,
            hint: 'FeedInPriority in these ranges, SelfUse outside', fields: [
                {type: 'ranges', key: 'inverter.manager.export.priority.times'},
            ]},
        {title: 'Force discharge', toggle: 'inverter.manager.force.discharge', needsExport: true,
            hint: 'Sell to the grid in the most expensive segments of the day', fields: [
                {type: 'stepper', key: 'inverter.manager.force.discharge.minimal.price', label: 'Minimal net price',
                    hint: 'CZK/kWh after fees, incl. VAT', step: 0.5, min: 0, max: 50, unit: '', decimals: 1},
                {type: 'stepper', key: 'inverter.manager.force.discharge.minimal.soc', label: 'Discharge down to',
                    step: 5, min: 10, max: 100, unit: '%'},
            ]},
        {title: 'Grid', needsExport: true, fields: [
            {type: 'switch', key: 'pgridBias', label: 'Pgrid bias',
                hint: 'Keep ~40 W flowing to the grid instead of ~0 W, so the house never draws from it'},
        ]},
    ],
};

/**
 * The dialog without the settings that feed the grid, unless the server says export is allowed, and without the
 * force charge where the inverter cannot do it (it stays while it is on).
 */
function inverterSettings(item) {
    const exportAllowed = item.exportAllowed === true;
    const forceCharge = !!item.forceCharge && (!item.forceCharge.unavailable || forceChargeIsOn(item));
    return {
        ...INVERTER_SETTINGS,
        lanes: INVERTER_SETTINGS.lanes.filter(l => exportAllowed || !l.needsExport),
        groups: INVERTER_SETTINGS.groups.filter(g => (exportAllowed || !g.needsExport)
            && (forceCharge || !g.needsForceCharge)),
    };
}

class InverterItem extends AdditionalSvgToolItem {
    constructor() {
        super('inverter', 125)
        this.mode = undefined;
        this.batMode = undefined;
        this.manualMode = undefined;
        this.vppMode = undefined;
        this.exportAllowed = undefined;
        this.batteryOwner = undefined;
        this.refusedOwner = undefined;
        this.refusal = undefined;
        this.forceCharge = undefined;
        this.pgridBias = undefined;
        this.pvPwr = undefined;
        this.acPwr = undefined;
        this.feedInPwr = undefined;
        this.load = undefined;
        this.diff = undefined;
        this.batPwr = undefined;
        this.batSoc = undefined;
        this.yieldToday = undefined;
        this.pvYieldToday = undefined;
        this.consumedToday = undefined;
        this.feedInToday = undefined;
        for (let i = 1; i <= 3; i++) {
            this['load' + i] = undefined;
            this['feedIn' + i] = undefined;
        }
    }

    onCanvasCreatedImpl() {
        this.textLines = [];
        for (let i = 0; i < 7; i++) {
            this.textLines.push(this.svg.text('?').move(5, i * 17).font(this.baseFont));
        }
        this.batModeIcon = this.svg.text('?').move(this.canvasWidth - 17, 0).font(this.baseFont);
        this.openSettingsOnClick(inverterSettings);
        this.showOnData.push(...this.textLines, this.batModeIcon);
        this.hideOnNoData.push(...this.textLines, this.batModeIcon);
    }

    drawImpl() {
        this.textLines[0].text((this.mode === 'Waiting') ? "⊘"
            : (this.mode === 'Checking') ? "↻"
                : (this.mode === 'Idle') ? "💤"
                    : (this.pvPwr === 0) ? '☁'
                        : ((this.pvPwr < 1000) ? '🌥'
                            : (this.pvPwr < 3500) ? '🌤'
                                : '😎')
                        + ' ' + this.pvPwr + ' W');
        this.textLines[1].text((this.mode === 'EPSMode') ? '🏡 ❌ 🏭 ' :
            (this.feedInPwr > 0) ? '🏡 ▶ 🏭 ' + this.feedInPwr + ' W' : '🏡 ◀ 🏭 ' + -this.feedInPwr + ' W');

        let batteryText = '🔋 ' + this.batSoc + '%';
        if (this.batPwr !== 0) {
            batteryText += ((this.batPwr > 0) ? " ▲" : " ▼") + Math.abs(this.batPwr) + ' W';
        }
        this.textLines[2].text(batteryText);
        this.textLines[3].text('💡 ' + this.load + ' W');
        this.textLines[4].text('∑😎 ' + this.pvYieldToday + ' kWh');
        this.textLines[5].text('∑ ◀ 🏭 ' + this.consumedToday + ' kWh');
        this.textLines[6].text('∑ ▶ 🏭 ' + this.feedInToday + ' kWh');

        // a running VPP mode overrides the battery mode
        this.batModeIcon.text(
            (this.vppMode > 0) ? '📡' :
            (this.batMode === 'SelfUse') ? '🏡' :
            (this.batMode === 'FeedInPriority') ? '🏭' :
            (this.batMode === 'BackUp') ? '🔋' :
            (this.batMode === 'Manual') ? '✋' : '?');
    }
}

function formatWatts(w) {
    return Math.round(w).toLocaleString('cs-CZ') + ' W';
}

/**
 * Grid meter power signed as export (+) or import (−).
 */
function gridCellHtml(w, cls) {
    const dir = w >= 0 ? 'settings-export' : 'settings-import';
    return `<div class="settings-num ${dir} ${cls}">${w >= 0 ? '+' : '−'}${formatWatts(Math.abs(w))}</div>`;
}

/**
 * Grid meter power with a bar of the phase current (|P| / U, power factor ignored) against the main breaker.
 * Without a measured voltage the nominal one is used and the current is marked as approximate.
 */
function gridPhaseHtml(w, voltage, breakerAmps) {
    const measured = voltage > 0;
    const amps = Math.abs(w) / (measured ? voltage : NOMINAL_PHASE_VOLTAGE);
    const ratio = breakerAmps > 0 ? amps / breakerAmps : 0;
    const title = measured ? `${voltage.toFixed(1)} V` : `no voltage reported, ${NOMINAL_PHASE_VOLTAGE} V assumed`;
    return `<div class="settings-phase-load">
            <span class="settings-bar${ratio > PHASE_WARN_RATIO ? ' warn' : ''}" aria-hidden="true"><i style="width:${Math.min(100, ratio * 100)}%"></i></span>
            <span class="settings-value settings-amps" title="${title}">${measured ? '' : '≈'}${amps.toFixed(1)} A</span>
            ${gridCellHtml(w, '')}</div>`;
}

/**
 * Rows telling which feature holds the battery through a VPP mode, and which one wants it and cannot get it.
 * Empty when the inverter is not managed.
 */
function batteryOwnerRowsHtml(item) {
    if (item.batteryOwner === undefined) {
        return '';
    }
    const label = owner => BATTERY_OWNER_LABELS[owner] || owner;
    const held = item.batteryOwner !== 'NONE';
    let html = `<div class="settings-row"><span class="settings-label">Battery held by<span class="settings-hint">The feature that runs the remote control mode</span></span>
                ${held ? `<span class="settings-chip">${label(item.batteryOwner)}</span>` : '<span class="settings-muted">Nobody</span>'}</div>`;
    if (item.refusal) {
        html += `<div class="settings-row"><span class="settings-label">${label(item.refusedOwner)} cannot run<span class="settings-hint">Wanted now, but not started</span></span>
                <span class="settings-chip settings-fault">${item.refusal}</span></div>`;
    }
    return html;
}

/**
 * Details tab: modes, the house load per phase and the grid current per phase, bars scaled to the main breaker.
 */
function inverterDetailsHtml(item, options) {
    const breakerAmps = Number(options['inverter.phase.breaker.amps']);
    const manual = item.batMode === 'Manual';
    const manualLabel = MANUAL_MODE_LABELS[item.manualMode] || item.manualMode;
    const vppLabel = VPP_MODE_LABELS[item.vppMode] || `Mode ${item.vppMode}`;
    let rows = '';
    let totalLoad = 0;
    let totalGrid = 0;
    for (let i = 1; i <= 3; i++) {
        const load = item['load' + i];
        const grid = item['feedIn' + i];
        totalLoad += load;
        totalGrid += grid;
        rows += `<div class="settings-value">L${i}</div>
            <div class="settings-value settings-num">${formatWatts(load)}</div>
            ${gridPhaseHtml(grid, item['voltage' + i], breakerAmps)}`;
    }
    const scale = breakerAmps > 0 ? `grid current |P| / U against the ${breakerAmps} A breaker` : 'loading…';
    return `<div class="settings-group">
            <span class="settings-group-title">Mode</span>
            <div class="settings-row"><span class="settings-label">Inverter</span><span class="settings-value">${item.mode}</span></div>
            <div class="settings-row"><span class="settings-label">Battery</span><span class="settings-value">${item.batMode}</span></div>
            <div class="settings-row"><span class="settings-label">Remote control<span class="settings-hint">A temporary VPP mode overrides the battery mode</span></span>
                ${item.vppMode > 0 ? `<span class="settings-chip">${vppLabel}</span>` : '<span class="settings-muted">Off</span>'}</div>
            ${batteryOwnerRowsHtml(item)}
            <div class="settings-row"><span class="settings-label">Pgrid bias</span><span class="settings-value">${item.pgridBias}</span></div>
            <div class="settings-row"><span class="settings-label">Manual mode<span class="settings-hint">Applies only while the battery mode is Manual</span></span>
                ${manual ? `<span class="settings-chip">${manualLabel}</span>` : `<span class="settings-muted">${manualLabel}</span>`}</div>
        </div>
        <div class="settings-group">
            <div class="settings-group-head"><span class="settings-group-title">Load per phase</span>
                <span><span class="settings-export">+ export</span> · <span class="settings-import">− import</span></span></div>
            <div class="settings-phases">
                <div class="settings-th"></div><div class="settings-th settings-num">House load</div><div class="settings-th settings-num">Grid</div>
                ${rows}
                <div class="settings-total">Σ</div><div class="settings-total settings-num">${formatWatts(totalLoad)}</div>
                ${gridCellHtml(totalGrid, 'settings-total')}
            </div>
            <span class="settings-hint">House load = inverter output + EPS − grid. Bars: ${scale}, orange above ${PHASE_WARN_RATIO * 100} %.</span>
        </div>`;
}

// ---------------------------------------------------------------- price chart and force charge

const INVERTER_SLOT_MS = 15 * 60_000;
const INVERTER_HIGH_TARIFF_KEY = 'inverter.manager.high.tariff.times';
const INVERTER_EXPORT_PRIORITY_KEY = 'inverter.manager.export.priority.times';
const INVERTER_EXPORT_PRIORITY_TOGGLE = 'inverter.manager.export.priority.timer.enabled';
const INVERTER_PRICE_COLOR = '#3b5f8f';
const FORCE_CHARGE_COLOR = '#1f8a4c';
const FORCE_CHARGE_FILL = 'rgba(31, 138, 76, .30)';
const PROJECTED_SOC_COLOR = '#0f766e';
// layout of the chart in SVG units; showSoc is the legend toggle of the projected SoC
const INVERTER_CHART = {W: 360, L: 34, R: 26, T: 12, plotB: 128, laneH: 8, laneGap: 3, showSoc: true};

/**
 * Prices of the electricity price widget on the page; null until it has data.
 */
function inverterPrices() {
    const p = typeof EPriceItem !== 'undefined' ? EPriceItem.instance : null;
    return p && p.updatedWithValidData ? p.data : null;
}

function inverterPriceAt(prices, t) {
    const v = prices && prices.values.find(p => p.time <= t && t < p.time + INVERTER_SLOT_MS);
    return v ? v.price : null;
}

function inverterClock(millis) {
    const d = new Date(millis);
    return `${d.getHours()}:${String(d.getMinutes()).padStart(2, '0')}`;
}

function inverterWhen(millis) {
    return `${inverterClock(millis)} ${SettingsSheet.fmtDay(millis)}`;
}

/**
 * Daily ranges "H:mm-H:mm;..." as absolute [from, to] pairs between x0 and x1; none while they are invalid.
 */
function inverterRangesAbsolute(rangesStr, x0, x1) {
    if (!rangesStr || SettingsSheet.validateRanges(rangesStr)) return [];
    const out = [];
    const day = new Date(x0);
    day.setHours(0, 0, 0, 0);
    for (let d = day.getTime(); d < x1; d += 24 * 3_600_000) {
        SettingsSheet.parseRanges(rangesStr).flatMap(SettingsSheet.segments).forEach(([s, e]) => {
            const a = Math.max(x0, new Date(d).setHours(0, s, 0, 0)), b = Math.min(x1, new Date(d).setHours(0, e, 0, 0));
            if (b > a) out.push([a, b]);
        });
    }
    return out;
}

/**
 * The plan of the server while the switch in the form is on: drawn solid once it is saved, pale and dashed before.
 */
function forceChargeShownPlan(sheet) {
    const fc = sheet.item.forceCharge;
    if (!fc || sheet.state[FORCE_CHARGE_KEY] !== 'true' || !fc.slots || !(fc.deadline > 0)) return null;
    return {slots: fc.slots, saved: forceChargeIsOn(sheet.item)};
}

/**
 * Price steps from the current hour to the end of the day of the force charge deadline. Lanes under the plot share
 * its time axis: high tariff, feed-in priority (pale while its timer is off) and the charge slots; the ranges are
 * those of the form.
 */
function inverterPriceChartSvg(sheet, now) {
    const {W, L, R, T, plotB, laneH, laneGap} = INVERTER_CHART;
    const item = sheet.item;
    const state = sheet.state;
    const fc = item.forceCharge;
    const prices = inverterPrices();
    const plan = forceChargeShownPlan(sheet);
    const lanes = [{label: 'HT', key: INVERTER_HIGH_TARIFF_KEY, color: '#c0392b', opacity: 1}];
    if (item.exportAllowed === true) {
        lanes.push({label: 'Feed-in', key: INVERTER_EXPORT_PRIORITY_KEY, color: '#2e6fb7',
            opacity: state[INVERTER_EXPORT_PRIORITY_TOGGLE] === 'true' ? 1 : .25});
    }
    if (plan) lanes.push({label: 'Charge'});
    const laneTop = plotB + 6;
    const lanesBottom = laneTop + lanes.length * (laneH + laneGap) - laneGap;
    const H = lanesBottom + 26;
    if (!prices) {
        return `<svg viewBox="0 0 ${W} ${H}" role="img" aria-label="Electricity price"><text x="${W / 2}" y="${H / 2}"
            font-size="11" fill="#5b665f" text-anchor="middle">Waiting for the prices…</text></svg>`;
    }
    const deadline = fc && fc.deadline > 0 ? fc.deadline : null;
    const x0 = new Date(now).setMinutes(0, 0, 0);
    const dayStart = new Date(deadline ?? now);
    dayStart.setHours(0, 0, 0, 0);
    const x1 = dayStart.getTime() + 24 * 3_600_000;
    const x = t => L + (W - L - R) * (t - x0) / (x1 - x0);
    const vals = [];
    for (let t = x0; t < x1; t += INVERTER_SLOT_MS) {
        const p = inverterPriceAt(prices, t);
        if (p !== null) vals.push(p);
    }
    const yMax = Math.ceil((vals.length ? Math.max(...vals) : 6) + 0.4);
    const y = p => T + (plotB - T) * (1 - p / yMax);
    const ySoc = v => T + (plotB - T) * (1 - v / 100);
    const showSoc = INVERTER_CHART.showSoc && plan && deadline;
    let s = '';
    for (let p = 0; p <= yMax; p++) {
        s += `<line x1="${L}" x2="${W - R}" y1="${y(p)}" y2="${y(p)}" stroke="#c9cfca" stroke-width="${p === 0 ? 1 : .5}"></line>`;
        if (p % 2 === 0) s += `<text x="${L - 5}" y="${y(p) + 3}" font-size="9" fill="#5b665f" text-anchor="end">${p}</text>`;
    }
    s += `<text x="1" y="${T - 4}" font-size="8" fill="#5b665f">Kč/kWh</text>`;
    if (showSoc) {
        for (const v of [0, 50, 100]) {
            s += `<text x="${W - R + 4}" y="${ySoc(v) + 3}" font-size="8" fill="${PROJECTED_SOC_COLOR}">${v}%</text>`;
        }
        s += `<text x="${W - 1}" y="${T - 4}" font-size="8" fill="${PROJECTED_SOC_COLOR}" text-anchor="end">SoC</text>`;
    }
    let unknown = null;
    for (let t = x0; t < x1; t += INVERTER_SLOT_MS) {
        if (inverterPriceAt(prices, t) === null) {
            unknown = t;
            break;
        }
    }
    if (unknown !== null) {
        s += `<rect x="${x(unknown)}" y="${T}" width="${x(x1) - x(unknown)}" height="${plotB - T}" fill="#eef0ee"></rect>
            <text x="${(x(unknown) + x(x1)) / 2}" y="${(T + plotB) / 2}" font-size="9" fill="#5b665f" text-anchor="middle">prices not published yet</text>`;
    }
    const planOpacity = plan && plan.saved ? 1 : .55;
    if (plan) {
        for (const sl of plan.slots) {
            const p = inverterPriceAt(prices, sl.from);
            const a = Math.max(sl.from, x0);
            if (p === null || sl.to <= a) continue;
            const top = Math.min(y(p), y(0));
            s += `<rect x="${x(a) + .5}" y="${top}" width="${Math.max(0, x(sl.to) - x(a) - 1)}" height="${Math.abs(y(0) - y(p))}"
                fill="${FORCE_CHARGE_FILL}" stroke="${FORCE_CHARGE_COLOR}" stroke-width=".6" opacity="${planOpacity}"
                ${plan.saved ? '' : 'stroke-dasharray="2 1.5"'}></rect>`;
        }
    }
    let d = '';
    for (let t = x0; t < x1; t += INVERTER_SLOT_MS) {
        const p = inverterPriceAt(prices, t);
        if (p === null) break;
        d += `${d ? 'L' : 'M'}${x(t)} ${y(p)} L${x(t + INVERTER_SLOT_MS)} ${y(p)} `;
    }
    s += `<path d="${d}" fill="none" stroke="${INVERTER_PRICE_COLOR}" stroke-width="1.8" stroke-linejoin="round"></path>`;
    // projected SoC: flat (the battery sleeps below the target) and rising in the charge slots
    if (showSoc) {
        const perKwh = fc.kwh > 0 ? (fc.finalSoc - item.batSoc) / fc.kwh : 0;
        let soc = item.batSoc;
        let sd = `M${x(now)} ${ySoc(soc)} `;
        for (const sl of plan.slots) {
            sd += `L${x(Math.max(now, sl.from))} ${ySoc(soc)} `;
            soc = Math.min(100, soc + sl.kwh * perKwh);
            sd += `L${x(sl.to)} ${ySoc(soc)} `;
        }
        sd += `L${x(deadline)} ${ySoc(soc)}`;
        s += `<path d="${sd}" fill="none" stroke="${PROJECTED_SOC_COLOR}" stroke-width="1.4" stroke-dasharray="4 2" opacity="${planOpacity}"></path>
            <circle cx="${x(deadline)}" cy="${ySoc(fc.targetSoc)}" r="3" fill="none" stroke="${PROJECTED_SOC_COLOR}" stroke-width="1.4"></circle>`;
    }
    lanes.forEach((lane, i) => {
        const ly = laneTop + i * (laneH + laneGap);
        s += `<rect x="${L}" y="${ly}" width="${W - L - R}" height="${laneH}" rx="2" fill="#eef0ee"></rect>
            <text x="${L - 4}" y="${ly + laneH - 1}" font-size="7.5" fill="#5b665f" text-anchor="end">${lane.label}</text>`;
        const blocks = lane.key ? inverterRangesAbsolute(state[lane.key], x0, x1)
            : forceChargeBlocks(plan.slots).map(b => [Math.max(b[0], x0), b[1]]);
        blocks.forEach(([a, b]) => {
            s += `<rect x="${x(a)}" y="${ly}" width="${Math.max(1, x(b) - x(a))}" height="${laneH}" rx="2"
                fill="${lane.color || FORCE_CHARGE_COLOR}" opacity="${lane.key ? lane.opacity : planOpacity}"></rect>`;
        });
    });
    // ticks every 4 hours from the local midnight of the first day
    const firstDay = new Date(x0).setHours(0, 0, 0, 0);
    for (let t = firstDay; t <= x1; t += 14_400_000) {
        if (t < x0) continue;
        const midnight = new Date(t).getHours() === 0;
        s += `<line x1="${x(t)}" x2="${x(t)}" y1="${lanesBottom}" y2="${lanesBottom + (midnight ? 6 : 3)}" stroke="#5b665f"></line>
            <text x="${x(t)}" y="${H - 12}" font-size="9" fill="#5b665f" text-anchor="middle">${inverterClock(t)}</text>`;
        if (midnight) s += `<text x="${x(t)}" y="${H - 2}" font-size="8" fill="#5b665f" text-anchor="middle">${SettingsSheet.fmtDay(t)}</text>`;
    }
    s += `<line x1="${x(now)}" x2="${x(now)}" y1="${T}" y2="${lanesBottom + 2}" stroke="#1d2420" stroke-width="1.5"></line>
        <text x="${x(now) + 3}" y="${T + 8}" font-size="8" fill="#1d2420">now</text>`;
    if (plan) {
        const color = plan.saved ? '#1f6f4a' : '#7f8a83';
        s += `<line x1="${x(deadline)}" x2="${x(deadline)}" y1="${T}" y2="${lanesBottom + 2}" stroke="${color}" stroke-width="1.2"
                stroke-dasharray="4 3"></line>
            <text x="${x(deadline) - 3}" y="${T + 8}" font-size="8" fill="${color}" text-anchor="end">until ${inverterClock(deadline)} · ${fc.targetSoc} %</text>`;
    }
    return `<svg viewBox="0 0 ${W} ${H}" role="img" aria-label="Electricity price with the tariff ranges and the charge slots"
        data-x0="${x0}" data-x1="${x1}" data-h="${H}" data-ymax="${yMax}">${s}</svg>`;
}

/**
 * Adjacent charge slots merged into [from, to] blocks.
 */
function forceChargeBlocks(slots) {
    const blocks = [];
    slots.forEach(sl => {
        const last = blocks[blocks.length - 1];
        if (last && last[1] === sl.from) last[1] = sl.to;
        else blocks.push([sl.from, sl.to]);
    });
    return blocks;
}

function inverterPriceLiveHtml(item, sheet) {
    if (!sheet.state) return '';
    // whole minutes, so the chart is drawn again only when something changed
    const now = Math.floor(Date.now() / 60_000) * 60_000;
    const plan = forceChargeShownPlan(sheet);
    const exportLegend = item.exportAllowed === true ? '<span><i style="background:#2e6fb7"></i>Feed-in priority</span>' : '';
    const planLegend = plan ? `<span><i style="background:${FORCE_CHARGE_FILL};border:1px solid ${FORCE_CHARGE_COLOR}"></i>charge${plan.saved ? '' : ' (unsaved)'}</span>
        <label class="settings-legend-toggle"><input type="checkbox" class="settings-inv-soc" ${INVERTER_CHART.showSoc ? 'checked' : ''}>
            <i class="settings-legend-dash" style="background:repeating-linear-gradient(90deg,${PROJECTED_SOC_COLOR} 0 4px,transparent 4px 6px)"></i>projected SoC</label>` : '';
    return `<div class="settings-group">
            <span class="settings-group-title">Electricity price</span>
            <div class="settings-chart">${inverterPriceChartSvg(sheet, now)}<div class="settings-chart-tip" hidden></div></div>
            <div class="settings-legend"><span><i style="background:${INVERTER_PRICE_COLOR};height:3px"></i>spot price</span>
                <span><i style="background:#c0392b"></i>High tariff</span>${exportLegend}${planLegend}</div>
        </div>`;
}

function bindInverterPriceLive(el, sheet) {
    const socToggle = el.querySelector('.settings-inv-soc');
    if (socToggle) {
        socToggle.addEventListener('change', e => {
            INVERTER_CHART.showSoc = e.target.checked;
            sheet.renderLive();
        });
    }
    const svg = el.querySelector('.settings-chart svg');
    const tip = el.querySelector('.settings-chart-tip');
    if (!svg || !svg.dataset.x0) return;
    const {W, L, R, T, plotB} = INVERTER_CHART;
    const x0 = Number(svg.dataset.x0), x1 = Number(svg.dataset.x1), H = Number(svg.dataset.h), yMax = Number(svg.dataset.ymax);
    const fmtKc = v => v.toFixed(2).replace('.', ',');
    const show = ev => {
        const rect = svg.getBoundingClientRect();
        const t = Math.floor((x0 + ((ev.clientX - rect.left) / rect.width * W - L) * (x1 - x0) / (W - L - R)) / INVERTER_SLOT_MS)
            * INVERTER_SLOT_MS;
        const p = inverterPriceAt(inverterPrices(), t);
        if (p === null || t < x0 || t >= x1) {
            tip.hidden = true;
            return;
        }
        const parts = [`${inverterClock(t)}–${inverterClock(t + INVERTER_SLOT_MS)}`, `${fmtKc(p)} Kč/kWh`];
        if (inverterRangesAbsolute(sheet.state[INVERTER_HIGH_TARIFF_KEY], t, t + INVERTER_SLOT_MS).length) parts.push('HT');
        const plan = forceChargeShownPlan(sheet);
        if (plan && plan.slots.some(sl => sl.from === t)) parts.push('charge');
        tip.textContent = parts.join(' · ');
        tip.hidden = false;
        const xMid = (L + (W - L - R) * (t + INVERTER_SLOT_MS / 2 - x0) / (x1 - x0)) / W * rect.width;
        tip.style.left = Math.max(90, Math.min(rect.width - 90, xMid)) + 'px';
        tip.style.top = ((T + (plotB - T) * (1 - Math.max(0, p) / yMax)) / H * rect.height) + 'px';
    };
    svg.addEventListener('pointermove', show);
    svg.addEventListener('pointerdown', show);
    svg.addEventListener('pointerleave', () => {
        tip.hidden = true;
    });
}

/**
 * The target and the deadline of the force charge, or why it cannot be turned on.
 */
function forceChargeGroupHint(state, item) {
    const fc = item.forceCharge;
    if (!fc) return '';
    if (fc.unavailable) return {text: `Not available: ${fc.unavailable}`, error: true};
    if (fc.blocked) return {text: fc.blocked, error: true};
    if (!(fc.deadline > 0)) return 'Charge from the grid before the next high tariff';
    return `To ${fc.targetSoc} % by ${inverterWhen(fc.deadline)}${fc.endOfPrices ? ' (end of prices)' : ''}`;
}

/**
 * Tiles of the plan: the charging time left, the energy with the SoC change and the cost at the spot price.
 */
function forceChargeTilesHtml(state, item) {
    const fc = item.forceCharge;
    if (!fc || fc.blocked || fc.unavailable || !(fc.deadline > 0)) return '';
    let html;
    if (fc.nothingToCharge) {
        html = `<p class="settings-hint">Battery is at ${item.batSoc} %, the target is ${fc.targetSoc} %: nothing to charge.</p>`;
    } else if (!fc.slots || !fc.slots.length) {
        html = `<p class="settings-hint">No whole slot outside the high tariff is left before ${inverterClock(fc.deadline)}.</p>`;
    } else {
        const now = Date.now();
        const minutes = Math.round(fc.slots.reduce((sum, sl) => sum + sl.to - Math.max(now, sl.from), 0) / 60_000);
        html = `<div class="settings-summary">
            <div><span class="settings-value">${SettingsSheet.fmtMin(minutes)} h</span><span class="settings-hint">charging</span></div>
            <div><span class="settings-value">${fc.kwh.toFixed(1).replace('.', ',')} kWh</span>
                <span class="settings-hint">${item.batSoc} → ${Math.round(fc.finalSoc)} %</span></div>
            <div><span class="settings-value">≈ ${Math.round(fc.cost)} Kč</span><span class="settings-hint">at spot price</span></div></div>`;
    }
    if (item.refusedOwner === 'FORCE_CHARGE' && item.refusal) {
        html += `<p class="settings-err">Cannot charge now: ${item.refusal}</p>`;
    }
    return html;
}
