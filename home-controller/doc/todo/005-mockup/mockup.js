'use strict';

/*
 * Mockup of the inverter settings tab with an electricity price chart and a one-shot "Force charge".
 * Uses the real SettingsSheet, INVERTER_SETTINGS and the floor heater helpers; everything here is new.
 */

const FC_KEYS = {
    targetSoc: 'inverter.forceCharge.targetSoc',
    target: 'inverter.forceCharge.targetMinutes',
    schedule: 'inverter.forceCharge.schedule',
    plan: 'inverter.forceCharge.plan',
};
const HT_KEY = 'inverter.manager.high.tariff.times';
const FIP_KEY = 'inverter.manager.export.priority.times';
const FIP_TOGGLE = 'inverter.manager.export.priority.timer.enabled';

// deployment constants of the planner, see doc/todo/005-battery-grid-charge-planner.md
const BATTERY_KWH = 10;
const CHARGE_KW = 4.8;
const HOUSE_KW = 0.4;
const WEAR_KC = 1.0;
const MIN_DISCHARGE_SLOTS = 4;

const PLAN_COLORS = {C: '#1f8a4c', H: '#9aa39d', D: '#8e44ad'};
const PLAN_FILLS = {C: 'rgba(31, 138, 76, .30)', D: 'rgba(142, 68, 173, .25)'};
const PLAN_LABELS = {C: 'Charge', H: 'Battery idle', D: 'Battery supplies the house'};
const SOC_COLOR = '#0f766e';
const INV_CHART = {showSoc: true};

// ---------------------------------------------------------------- simulated data

const MOCK = {now: 0, published: true};

function mockNow() {
    const [h, m] = document.getElementById('mockNow').value.split(':').map(Number);
    const d = new Date();
    d.setHours(h, m, 0, 0);
    return d.getTime();
}

/** Spot price incl. fees for today and (if published) tomorrow, 15-minute slots, deterministic noise. */
function mockPrices(published) {
    const shape = [7.4, 7.0, 6.6, 6.2, 6.0, 6.6, 8.2, 12.5, 14.8, 13.2, 11.0, 10.0, 9.6, 9.8, 10.5, 11.4, 12.2, 13.6,
        15.2, 14.6, 12.8, 10.6, 9.0, 8.0, 7.4];
    let seed = 7;
    const rnd = () => (seed = (seed * 16807) % 2147483647) / 2147483647;
    const start = new Date();
    start.setHours(0, 0, 0, 0);
    const values = [];
    for (let day = 0; day < (published ? 2 : 1); day++) {
        const dayStart = new Date(start);
        dayStart.setDate(dayStart.getDate() + day);
        for (let q = 0; q < 96; q++) {
            const h = q / 4;
            const base = shape[Math.floor(h)] + (shape[Math.floor(h) + 1] - shape[Math.floor(h)]) * (h % 1);
            const price = (day ? base * 0.94 - 0.3 : base) + (rnd() - 0.5) * 1.1;
            values.push({time: dayStart.getTime() + q * SLOT_MS, price: Math.round(price * 100) / 100});
        }
    }
    return {values};
}

const STORED = {
    'inverter.manager.minimal.soc': '20',
    'inverter.manager.high.tariff.battery.reserve': '10',
    [HT_KEY]: '7:00-11:00;17:00-21:00',
    [FIP_KEY]: '10:00-14:00',
    [FIP_TOGGLE]: 'true',
    'inverter.manager.force.discharge': 'false',
    'inverter.manager.force.discharge.minimal.price': '5.0',
    'inverter.manager.force.discharge.minimal.soc': '30',
    'inverter.phase.breaker.amps': '25',
    [FC_KEYS.targetSoc]: '80',
    [FC_KEYS.target]: '360',
    [FC_KEYS.schedule]: 'false',
    [FC_KEYS.plan]: '',
};

const item = {
    id: 'inverter', hasData: () => true, exportAllowed: true,
    mode: 'Normal', batMode: 'SelfUse', manualMode: 'Stop', vppMode: 0, batteryOwner: 'NONE', pgridBias: 'Disable',
    batSoc: 35, load1: 420, load2: 310, load3: 650, feedIn1: -380, feedIn2: -290, feedIn3: -610,
    voltage1: 231.2, voltage2: 229.8, voltage3: 232.0,
    prices: null,
};

const MOCK_STORE = {
    load: keys => Promise.resolve(Object.fromEntries(keys.map(k => [k, k === 'pgridBias' ? 'false' : STORED[k] ?? '']))),
    save: changes => {
        Object.assign(STORED, changes);
        return Promise.resolve();
    },
};

// ---------------------------------------------------------------- planner (simplified BatteryChargePlanner)

function priceAt(prices, t) {
    const v = prices && prices.values.find(p => p.time <= t && t < p.time + SLOT_MS);
    return v ? v.price : null;
}

function inRanges(rangesStr, t) {
    if (!rangesStr || SettingsSheet.validateRanges(rangesStr)) return false;
    const d = new Date(t);
    const m = d.getHours() * 60 + d.getMinutes();
    return SettingsSheet.parseRanges(rangesStr).flatMap(SettingsSheet.segments).some(([s, e]) => m >= s && m < e);
}

/**
 * Slots from the one in progress to the deadline, each C (charge), H (battery idle) or D (battery supplies the house),
 * with the simulated SoC at the end of each slot. Steps follow todo 005: cheapest slots charge, expensive slots
 * discharge when they pay for the recharge plus wear, discharge blocks shorter than an hour are dropped.
 */
function planForceCharge(prices, now, state, soc) {
    const deadline = floorHeaterDeadline(now, Number(state[FC_KEYS.target]));
    const targetSoc = Number(state[FC_KEYS.targetSoc]);
    const minSoc = Number(state['inverter.manager.minimal.soc']);
    // the high tariff reserve is not kept inside the window: the battery is recharged by the target time anyway
    const floorAt = () => minSoc;
    const slots = [];
    for (let t = Math.floor(now / SLOT_MS) * SLOT_MS; t < deadline; t += SLOT_MS) {
        const p = priceAt(prices, t);
        if (p === null) return {deadline, missing: t, targetSoc};
        slots.push({t, p, kind: 'H'});
    }
    const perCharge = CHARGE_KW / 4, perLoad = HOUSE_KW / 4;
    const need0 = Math.max(0, (targetSoc - soc) / 100 * BATTERY_KWH);
    const eligible = i => i > 0 && slots[i].p >= 0 && slots[i].kind !== 'D';

    const chooseCharge = need => {
        slots.forEach(s => { if (s.kind === 'C') s.kind = 'H'; });
        const n = Math.ceil(need / perCharge - 1e-9);
        if (n === 0) return true;
        // cheapest slots, ties go to the later one; with VPP a block costs no wake-up and no EEPROM write
        const cands = slots.map((s, i) => i).filter(eligible).sort((a, b) => slots[a].p - slots[b].p || b - a);
        cands.slice(0, n).forEach(i => slots[i].kind = 'C');
        return n <= cands.length;
    };
    const simulate = need => {
        let s = soc / 100 * BATTERY_KWH, charged = 0, ok = true;
        const socs = slots.map(sl => {
            if (sl.kind === 'C') {
                const add = Math.min(perCharge, need - charged, BATTERY_KWH - s);
                s += Math.max(0, add);
                charged += Math.max(0, add);
                sl.charged = Math.max(0, add);
            } else if (sl.kind === 'D') {
                if (s - perLoad < floorAt(sl.t) / 100 * BATTERY_KWH - 1e-9) ok = false;
                s -= perLoad;
            }
            return s / BATTERY_KWH * 100;
        });
        return {socs, ok, reached: charged >= need - 1e-6};
    };

    let need = need0;
    let feasible = chooseCharge(need);
    // step 2: discharge the expensive slots that pay for buying the energy back later
    const order = slots.map((s, i) => i).filter(i => slots[i].kind === 'H').sort((a, b) => slots[b].p - slots[a].p);
    for (const i of order) {
        if (slots[i].kind !== 'H') continue;
        const charges = slots.filter(s => s.kind === 'C');
        const leftover = charges.length * perCharge - need;
        const nextCheapest = slots.map((s, j) => j).filter(j => j !== i && eligible(j) && slots[j].kind === 'H')
            .reduce((best, j) => best === null || slots[j].p < slots[best].p ? j : best, null);
        const marginal = leftover >= perLoad && charges.length ? Math.max(...charges.map(s => s.p))
            : nextCheapest !== null ? slots[nextCheapest].p : Infinity;
        if (slots[i].p <= marginal + WEAR_KC) break;
        slots[i].kind = 'D';
        const sim = chooseCharge(need + perLoad) ? simulate(need + perLoad) : null;
        if (!sim || !sim.ok || !sim.reached) {
            slots[i].kind = 'H';
            chooseCharge(need);
            continue;
        }
        need += perLoad;
    }
    // step 3: drop discharge blocks shorter than an hour, they cost two EEPROM writes
    for (let i = 0; i < slots.length;) {
        if (slots[i].kind !== 'D') { i++; continue; }
        let j = i;
        while (j < slots.length && slots[j].kind === 'D') j++;
        if (j - i < MIN_DISCHARGE_SLOTS) for (let k = i; k < j; k++) slots[k].kind = 'H';
        i = j;
    }
    need = need0 + slots.filter(s => s.kind === 'D').length * perLoad;
    feasible = chooseCharge(need);
    const sim = simulate(need);
    return {deadline, slots, socs: sim.socs, reached: sim.reached && feasible, finalSoc: sim.socs[sim.socs.length - 1] ?? soc,
        need, targetSoc};
}

function planBlocks(plan) {
    const blocks = [];
    plan.slots.forEach((s, i) => {
        const last = blocks[blocks.length - 1];
        if (last && last.kind === s.kind) {
            last.to = s.t + SLOT_MS;
            last.slots.push(s);
        } else {
            blocks.push({kind: s.kind, from: s.t, to: s.t + SLOT_MS, slots: [s]});
        }
    });
    return blocks;
}

/** The switch is on in the form; the plan is drawn solid only once that is saved with the same targets. */
function forceChargeOn(sheet) {
    return sheet.state[FC_KEYS.schedule] === 'true';
}

function forceChargeSaved(sheet) {
    return [FC_KEYS.schedule, FC_KEYS.targetSoc, FC_KEYS.target].every(k => sheet.state[k] === sheet.loaded[k]);
}

function currentPlan(sheet) {
    return planForceCharge(item.prices, MOCK.now, sheet.state, item.batSoc);
}

// ---------------------------------------------------------------- chart

const kc = v => v.toFixed(2).replace('.', ',');
const kc1 = v => v.toFixed(1).replace('.', ',');

function dailyToAbsolute(rangesStr, x0, x1) {
    if (!rangesStr || SettingsSheet.validateRanges(rangesStr)) return [];
    const out = [];
    const day = new Date(x0);
    day.setHours(0, 0, 0, 0);
    for (let d = day.getTime(); d < x1; d += 24 * 3_600_000) {
        SettingsSheet.parseRanges(rangesStr).flatMap(SettingsSheet.segments).forEach(([s, e]) => {
            const a = Math.max(x0, d + s * 60_000), b = Math.min(x1, d + e * 60_000);
            if (b > a) out.push([a, b]);
        });
    }
    return out;
}

const CH = {W: 360, L: 34, R: 26, T: 12, plotB: 128, laneH: 8, laneGap: 3};

/**
 * Price steps from the current hour to the end of the target day. Lanes under the plot share its time axis:
 * high tariff, feed-in priority and the battery plan of the force charge.
 */
function inverterChartSvg(sheet, plan, now) {
    const {W, L, R, T, plotB, laneH, laneGap} = CH;
    const state = sheet.state;
    const prices = item.prices;
    const fipShown = item.exportAllowed === true;
    const lanes = [{label: 'HT', key: 'ht'}];
    if (fipShown) lanes.push({label: 'Feed-in', key: 'fip'});
    const fcOn = forceChargeOn(sheet);
    if (fcOn) lanes.push({label: 'Battery', key: 'plan'});
    const laneTop = plotB + 6;
    const lanesBottom = laneTop + lanes.length * (laneH + laneGap) - laneGap;
    const H = lanesBottom + 26;

    const x0 = new Date(now).setMinutes(0, 0, 0);
    const dayStart = new Date(plan.deadline);
    dayStart.setHours(0, 0, 0, 0);
    const x1 = dayStart.getTime() + 24 * 3_600_000;
    const x = t => L + (W - L - R) * (t - x0) / (x1 - x0);
    const vals = [];
    for (let t = x0; t < x1; t += SLOT_MS) {
        const p = priceAt(prices, t);
        if (p !== null) vals.push(p);
    }
    const yMax = Math.ceil((vals.length ? Math.max(...vals) : 6) + 0.4);
    const y = p => T + (plotB - T) * (1 - p / yMax);
    const ySoc = v => T + (plotB - T) * (1 - v / 100);
    let s = '';
    for (let p = 0; p <= yMax; p++) {
        s += `<line x1="${L}" x2="${W - R}" y1="${y(p)}" y2="${y(p)}" stroke="#c9cfca" stroke-width="${p === 0 ? 1 : .5}"></line>`;
        if (p % 2 === 0) s += `<text x="${L - 5}" y="${y(p) + 3}" font-size="9" fill="#5b665f" text-anchor="end">${p}</text>`;
    }
    s += `<text x="1" y="${T - 4}" font-size="8" fill="#5b665f">Kč/kWh</text>`;
    if (INV_CHART.showSoc && fcOn) {
        for (const v of [0, 50, 100]) {
            s += `<text x="${W - R + 4}" y="${ySoc(v) + 3}" font-size="8" fill="${SOC_COLOR}">${v}%</text>`;
        }
        s += `<text x="${W - 1}" y="${T - 4}" font-size="8" fill="${SOC_COLOR}" text-anchor="end">SoC</text>`;
    }
    let unknown = null;
    for (let t = x0; t < x1; t += SLOT_MS) {
        if (priceAt(prices, t) === null) { unknown = t; break; }
    }
    if (unknown !== null) {
        s += `<rect x="${x(unknown)}" y="${T}" width="${x(x1) - x(unknown)}" height="${plotB - T}" fill="#eef0ee"></rect>
            <text x="${(x(unknown) + x(x1)) / 2}" y="${(T + plotB) / 2}" font-size="9" fill="#5b665f" text-anchor="middle">prices not published yet</text>`;
    }
    const scheduled = forceChargeSaved(sheet);
    const planOpacity = scheduled ? 1 : .55;
    // charge and discharge slots filled under the price line
    if (fcOn && plan.slots) {
        for (const sl of plan.slots) {
            if (sl.kind === 'H') continue;
            const a = Math.max(sl.t, x0), b = sl.t + SLOT_MS;
            s += `<rect x="${x(a) + .5}" y="${y(sl.p)}" width="${Math.max(0, x(b) - x(a) - 1)}" height="${y(0) - y(sl.p)}"
                fill="${PLAN_FILLS[sl.kind]}" stroke="${PLAN_COLORS[sl.kind]}" stroke-width=".6" opacity="${planOpacity}"
                ${scheduled ? '' : 'stroke-dasharray="2 1.5"'}></rect>`;
        }
    }
    let d = '';
    for (let t = x0; t < x1; t += SLOT_MS) {
        const p = priceAt(prices, t);
        if (p === null) break;
        d += `${d ? 'L' : 'M'}${x(t)} ${y(p)} L${x(t + SLOT_MS)} ${y(p)} `;
    }
    s += `<path d="${d}" fill="none" stroke="#3b5f8f" stroke-width="1.8" stroke-linejoin="round"></path>`;
    // projected SoC of the plan
    if (INV_CHART.showSoc && fcOn && plan.slots) {
        let sd = `M${x(now)} ${ySoc(item.batSoc)} `;
        plan.slots.forEach((sl, i) => {
            sd += `L${x(sl.t + SLOT_MS)} ${ySoc(plan.socs[i])} `;
        });
        s += `<path d="${sd}" fill="none" stroke="${SOC_COLOR}" stroke-width="1.4" stroke-dasharray="4 2" opacity="${planOpacity}"></path>
            <circle cx="${x(plan.deadline)}" cy="${ySoc(plan.targetSoc)}" r="3" fill="none" stroke="${SOC_COLOR}" stroke-width="1.4"></circle>`;
    }
    // lanes
    const laneY = i => laneTop + i * (laneH + laneGap);
    lanes.forEach((lane, i) => {
        const ly = laneY(i);
        s += `<rect x="${L}" y="${ly}" width="${W - L - R}" height="${laneH}" rx="2" fill="#eef0ee"></rect>
            <text x="${L - 4}" y="${ly + laneH - 1}" font-size="7.5" fill="#5b665f" text-anchor="end">${lane.label}</text>`;
        if (lane.key === 'ht') {
            dailyToAbsolute(state[HT_KEY], x0, x1).forEach(([a, b]) => {
                s += `<rect x="${x(a)}" y="${ly}" width="${Math.max(1, x(b) - x(a))}" height="${laneH}" rx="2" fill="#c0392b"></rect>`;
            });
        } else if (lane.key === 'fip') {
            const timerOn = state[FIP_TOGGLE] === 'true';
            dailyToAbsolute(state[FIP_KEY], x0, x1).forEach(([a, b]) => {
                s += `<rect x="${x(a)}" y="${ly}" width="${Math.max(1, x(b) - x(a))}" height="${laneH}" rx="2" fill="#2e6fb7"
                    opacity="${timerOn ? 1 : .25}"></rect>`;
            });
        } else if (plan.slots) {
            planBlocks(plan).forEach(bl => {
                const a = Math.max(bl.from, x0);
                const fill = bl.kind === 'H' ? 'url(#inv-hold)' : PLAN_COLORS[bl.kind];
                s += `<rect x="${x(a)}" y="${ly}" width="${Math.max(1, x(bl.to) - x(a))}" height="${laneH}" rx="2" fill="${fill}"
                    opacity="${planOpacity}"></rect>`;
            });
        }
    });
    // ticks every 4 hours from the local midnight of the first day
    const firstDay = new Date(x0).setHours(0, 0, 0, 0);
    for (let t = firstDay; t <= x1; t += 14_400_000) {
        if (t < x0) continue;
        const midnight = new Date(t).getHours() === 0;
        s += `<line x1="${x(t)}" x2="${x(t)}" y1="${lanesBottom}" y2="${lanesBottom + (midnight ? 6 : 3)}" stroke="#5b665f"></line>
            <text x="${x(t)}" y="${H - 12}" font-size="9" fill="#5b665f" text-anchor="middle">${fmtClock(t)}</text>`;
        if (midnight) s += `<text x="${x(t)}" y="${H - 2}" font-size="8" fill="#5b665f" text-anchor="middle">${SettingsSheet.fmtDay(t)}</text>`;
    }
    const tColor = scheduled ? '#1f6f4a' : '#7f8a83';
    s += `<line x1="${x(now)}" x2="${x(now)}" y1="${T}" y2="${lanesBottom + 2}" stroke="#1d2420" stroke-width="1.5"></line>
        <text x="${x(now) + 3}" y="${T + 8}" font-size="8" fill="#1d2420">now</text>`;
    if (fcOn) s += `<line x1="${x(plan.deadline)}" x2="${x(plan.deadline)}" y1="${T}" y2="${lanesBottom + 2}" stroke="${tColor}" stroke-width="1.2"
            stroke-dasharray="4 3"></line>
        <text x="${x(plan.deadline) + 3}" y="${T + 8}" font-size="8" fill="${tColor}">target ${fmtClock(plan.deadline)} · ${plan.targetSoc} %</text>`;
    const defs = `<defs><pattern id="inv-hold" width="4" height="4" patternUnits="userSpaceOnUse" patternTransform="rotate(45)">
        <rect width="4" height="4" fill="#d5dad6"></rect><rect width="1.6" height="4" fill="#9aa39d"></rect></pattern></defs>`;
    return `<svg viewBox="0 0 ${W} ${H}" role="img" aria-label="Electricity price with the tariff ranges and the battery plan"
        data-x0="${x0}" data-x1="${x1}" data-h="${H}" data-ymax="${yMax}">${defs}${s}</svg>`;
}

function inverterLiveHtml(it, sheet) {
    const plan = currentPlan(sheet);
    const fcOn = forceChargeOn(sheet);
    const unsaved = forceChargeSaved(sheet) ? '' : ' (unsaved)';
    const fip = item.exportAllowed === true
        ? `<span><i style="background:#2e6fb7"></i>Feed-in priority</span>` : '';
    return `<div class="settings-group">
            <span class="settings-group-title">Electricity price</span>
            <div class="settings-chart">${inverterChartSvg(sheet, plan, MOCK.now)}<div class="settings-chart-tip" hidden></div></div>
            <div class="settings-legend"><span><i style="background:#3b5f8f;height:3px"></i>spot price</span>
                <span><i style="background:#c0392b"></i>High tariff</span>${fip}
                ${fcOn ? `<span><i style="background:${PLAN_FILLS.C};border:1px solid ${PLAN_COLORS.C}"></i>charge${unsaved}</span>
                <span><i style="background:repeating-linear-gradient(45deg,#9aa39d 0 1.5px,#d5dad6 1.5px 3px)"></i>battery idle</span>
                <span><i style="background:${PLAN_FILLS.D};border:1px solid ${PLAN_COLORS.D}"></i>battery supplies the house</span>
                <label class="settings-legend-toggle"><input type="checkbox" class="settings-inv-soc" ${INV_CHART.showSoc ? 'checked' : ''}>
                    <i class="settings-legend-dash" style="background:repeating-linear-gradient(90deg,${SOC_COLOR} 0 4px,transparent 4px 6px)"></i>projected SoC</label>` : ''}</div>
        </div>`;
}

function bindInverterLive(el, sheet) {
    const socToggle = el.querySelector('.settings-inv-soc');
    if (socToggle) socToggle.addEventListener('change', e => {
        INV_CHART.showSoc = e.target.checked;
        sheet.liveHtml = null;
        sheet.renderLive();
    });
    const svg = el.querySelector('.settings-chart svg');
    const tip = el.querySelector('.settings-chart-tip');
    const {W, L, R, T, plotB} = CH;
    const x0 = Number(svg.dataset.x0), x1 = Number(svg.dataset.x1), H = Number(svg.dataset.h), yMax = Number(svg.dataset.ymax);
    const show = ev => {
        const rect = svg.getBoundingClientRect();
        const t = Math.floor((x0 + ((ev.clientX - rect.left) / rect.width * W - L) * (x1 - x0) / (W - L - R)) / SLOT_MS) * SLOT_MS;
        const p = priceAt(item.prices, t);
        if (p === null || t < x0 || t >= x1) {
            tip.hidden = true;
            return;
        }
        const plan = currentPlan(sheet);
        const i = forceChargeOn(sheet) && plan.slots ? plan.slots.findIndex(s => s.t === t) : -1;
        const parts = [`${fmtClock(t)}–${fmtClock(t + SLOT_MS)}`, `${kc(p)} Kč/kWh`];
        if (inRanges(sheet.state[HT_KEY], t)) parts.push('HT');
        if (i >= 0) parts.push(PLAN_LABELS[plan.slots[i].kind].toLowerCase(), `SoC ${Math.round(plan.socs[i])} %`);
        tip.textContent = parts.join(' · ');
        tip.hidden = false;
        const xMid = (L + (W - L - R) * (t + SLOT_MS / 2 - x0) / (x1 - x0)) / W * rect.width;
        tip.style.left = Math.max(110, Math.min(rect.width - 110, xMid)) + 'px';
        tip.style.top = ((T + (plotB - T) * (1 - p / yMax)) / H * rect.height) + 'px';
    };
    svg.addEventListener('pointermove', show);
    svg.addEventListener('pointerdown', show);
    svg.addEventListener('pointerleave', () => { tip.hidden = true; });
}

// ---------------------------------------------------------------- force charge summary

function forceChargeSummaryHtml(state, it, sheet) {
    const plan = currentPlan(sheet);
    if (plan.missing) {
        return `<p class="settings-err" style="margin:8px 0 0">Prices until ${fmtWhen(plan.deadline)} are not published yet
            (OTE publishes tomorrow around 14:00).</p>`;
    }
    if (item.batSoc >= plan.targetSoc) {
        return `<p class="settings-hint" style="margin:8px 0 0">Battery is already at ${item.batSoc} %, nothing to charge.</p>`;
    }
    const charges = plan.slots.filter(s => s.kind === 'C');
    const kwh = charges.reduce((a, s) => a + (s.charged || 0), 0);
    const cost = charges.reduce((a, s) => a + (s.charged || 0) * s.p, 0);
    const minutes = charges.length * 15;
    return `<div class="settings-summary">
            <div><span class="settings-value">${SettingsSheet.fmtMin(minutes)} h</span><span class="settings-hint">charging</span></div>
            <div><span class="settings-value">${kc1(kwh)} kWh</span><span class="settings-hint">${item.batSoc} → ${Math.round(plan.finalSoc)} %</span></div>
            <div><span class="settings-value">≈ ${Math.round(cost)} Kč</span><span class="settings-hint">at spot price</span></div></div>`;
}

// ---------------------------------------------------------------- dialog config

const FC_HINT = 'Charge from the grid in the cheapest slots before a target time, one-shot';

/** The real inverter settings with the chart instead of the 24 h timeline and a Force charge group. */
function mockInverterSettings() {
    const base = inverterSettings(item);
    const groups = [...base.groups];
    const forceCharge = {title: 'Force charge', toggle: FC_KEYS.schedule, hint: FC_HINT, fields: [
        {type: 'stepper', key: FC_KEYS.targetSoc, label: 'Target SoC', hint: 'Battery charged at least to this',
            step: 5, min: 10, max: 100, unit: '%'},
        {type: 'stepper', key: FC_KEYS.target, label: 'Target time', hint: 'Charged by this time', step: 15, min: 0, max: 24 * 60 - 15,
            format: SettingsSheet.fmtMin},
        {type: 'custom', key: FC_KEYS.plan, render: forceChargeSummaryHtml},
    ]};
    // before the feed-in timer; without export that group is missing, so right after High tariff
    const feedIn = groups.findIndex(g => g.title === 'Feed-in priority timer');
    groups.splice(feedIn >= 0 ? feedIn : groups.findIndex(g => g.title === 'High tariff') + 1, 0, forceCharge);
    return {...base, store: MOCK_STORE, chartInsteadOfTimeline: true,
        live: {render: inverterLiveHtml, bind: bindInverterLive}, groups};
}

// ---------------------------------------------------------------- SettingsSheet extensions used by the mockup

const origRenderBody = SettingsSheet.prototype.renderBody;
SettingsSheet.prototype.renderBody = function () {
    origRenderBody.call(this);
    if (this.cfg.chartInsteadOfTimeline) {
        const tl = this.body.querySelector('.settings-timeline');
        if (tl) tl.remove();
    }
    this.renderCustom();
};
const origFieldHtml = SettingsSheet.prototype.fieldHtml;
SettingsSheet.prototype.fieldHtml = function (f) {
    return f.type === 'custom' ? `<div class="settings-custom" data-key="${f.key}"></div>` : origFieldHtml.call(this, f);
};
const origRenderLive = SettingsSheet.prototype.renderLive;
SettingsSheet.prototype.renderLive = function () {
    origRenderLive.call(this);
    this.renderCustom();
};
SettingsSheet.prototype.renderCustom = function () {
    if (!this.state) return;
    this.body.querySelectorAll('.settings-custom').forEach(el => {
        const html = this.fieldDef(el.dataset.key).render(this.state, this.item, this);
        if (el.dataset.html !== html) {
            el.dataset.html = html;
            el.innerHTML = html;
        }
    });
};
// the switch needs published prices up to the deadline, like canPlan of the floor heating
const origRefresh = SettingsSheet.prototype.refresh;
SettingsSheet.prototype.refresh = function () {
    origRefresh.call(this);
    const sw = this.body.querySelector(`input[data-key="${FC_KEYS.schedule}"]`);
    if (sw && this.state) {
        const plan = currentPlan(this);
        const blocked = !!plan.missing && !sw.checked;
        sw.disabled = blocked;
        const hint = sw.closest('.settings-group').querySelector('.settings-label .settings-hint');
        hint.textContent = blocked ? `Prices until ${fmtWhen(plan.deadline)} are not published yet` : FC_HINT;
        hint.style.color = blocked ? '#c0392b' : '';
    }
};

// ---------------------------------------------------------------- page

const style = document.createElement('style');
style.textContent = `
.settings-summary .settings-hint { display: block; }
`;
document.head.appendChild(style);

function syncMock() {
    MOCK.now = mockNow();
    item.batSoc = Number(document.getElementById('mockSoc').value);
    item.exportAllowed = document.getElementById('mockExport').checked;
    item.prices = mockPrices(document.getElementById('mockPublished').checked);
}

function openDialog() {
    syncMock();
    SettingsSheet.open(mockInverterSettings(), item);
    SettingsSheet.current.showTab('settings');
}

['mockNow', 'mockSoc', 'mockPublished'].forEach(id => document.getElementById(id).addEventListener('change', () => {
    syncMock();
    if (SettingsSheet.current) {
        SettingsSheet.current.liveHtml = null;
        SettingsSheet.itemDrawn(item);
        SettingsSheet.current.refresh();
    }
}));
// export changes the groups, so the dialog is opened again
document.getElementById('mockExport').addEventListener('change', openDialog);
document.getElementById('mockOpen').addEventListener('click', openDialog);
// ?now=13:00&soc=50&published=0 presets the controls
const params = new URLSearchParams(location.search);
if (params.has('now')) document.getElementById('mockNow').value = params.get('now');
if (params.has('soc')) document.getElementById('mockSoc').value = params.get('soc');
if (params.get('published') === '0') document.getElementById('mockPublished').checked = false;
openDialog();
// ?fc=1 flips the Force charge switch on (unsaved)
if (params.get('fc') === '1') {
    setTimeout(() => document.querySelector(`input[data-key="${FC_KEYS.schedule}"]`).click(), 50);
}
