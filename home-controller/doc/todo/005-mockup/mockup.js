'use strict';

/*
 * Mockup of the inverter settings tab with an electricity price chart and a one-shot "Force charge".
 * Uses the real SettingsSheet, INVERTER_SETTINGS and the floor heater helpers; everything here is new.
 * The design is in doc/todo/005-battery-grid-charge-planner.md.
 */

const FC_KEY = 'inverter.forceCharge';
const MIN_SOC = 'inverter.manager.minimal.soc';
const RESERVE = 'inverter.manager.high.tariff.battery.reserve';
const HT_KEY = 'inverter.manager.high.tariff.times';
const FIP_KEY = 'inverter.manager.export.priority.times';
const FIP_TOGGLE = 'inverter.manager.export.priority.timer.enabled';

// deployment constants of the planner
const BATTERY_KWH = 10;
const CHARGE_KW = 4.8;
const SLOT_KWH = CHARGE_KW / 4;
// a charge command wakes an Idle inverter and it charges about 330 s later
const WAKE_LEAD_MS = 6 * 60_000;

const CHARGE_COLOR = '#1f8a4c';
const CHARGE_FILL = 'rgba(31, 138, 76, .30)';
const SOC_COLOR = '#0f766e';
const INV_CHART = {showSoc: true};

// ---------------------------------------------------------------- simulated data

const MOCK = {now: 0};

function mockNow() {
    const [h, m] = document.getElementById('mockNow').value.split(':').map(Number);
    const d = new Date();
    d.setHours(h, m, 0, 0);
    return d.getTime();
}

/** Spot price incl. fees for today and tomorrow when published, 15-minute slots, deterministic noise. */
function mockPrices(today, tomorrow) {
    const shape = [7.4, 7.0, 6.6, 6.2, 6.0, 6.6, 8.2, 12.5, 14.8, 13.2, 11.0, 10.0, 9.6, 9.8, 10.5, 11.4, 12.2, 13.6,
        15.2, 14.6, 12.8, 10.6, 9.0, 8.0, 7.4];
    let seed = 7;
    const rnd = () => (seed = (seed * 16807) % 2147483647) / 2147483647;
    const start = new Date();
    start.setHours(0, 0, 0, 0);
    const values = [];
    const days = today ? (tomorrow ? 2 : 1) : 0;
    for (let day = 0; day < days; day++) {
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
    [MIN_SOC]: '20',
    [RESERVE]: '80',
    [HT_KEY]: '7:00-11:00;17:00-21:00',
    [FIP_KEY]: '10:00-14:00',
    [FIP_TOGGLE]: 'true',
    'inverter.manager.force.discharge': 'false',
    'inverter.manager.force.discharge.minimal.price': '5.0',
    'inverter.manager.force.discharge.minimal.soc': '30',
    'inverter.phase.breaker.amps': '25',
    [FC_KEY]: 'false',
};

const item = {
    id: 'inverter', hasData: () => true, exportAllowed: true, vpp: true,
    mode: 'Idle', batMode: 'SelfUse', manualMode: 'Stop', vppMode: 0, batteryOwner: 'NONE', pgridBias: 'Disable',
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

// ---------------------------------------------------------------- planner (simplified ForceChargePlanner)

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

/** The first minute after now when a high tariff range starts; a range continued over midnight is no start. */
function nextHighTariffStart(rangesStr, now) {
    if (!rangesStr || SettingsSheet.validateRanges(rangesStr)) return null;
    for (let t = Math.floor(now / 60_000) * 60_000 + 60_000; t < now + 48 * 3_600_000; t += 60_000) {
        if (inRanges(rangesStr, t) && !inRanges(rangesStr, t - 60_000)) return t;
    }
    return null;
}

function overlapsHighTariff(rangesStr, t) {
    for (let m = t; m < t + SLOT_MS; m += 60_000) {
        if (inRanges(rangesStr, m)) return true;
    }
    return false;
}

function targetSocOf(state) {
    return Math.min(100, Number(state[MIN_SOC]) + Number(state[RESERVE]));
}

/**
 * The charge slots from now to the deadline: the start of the next high tariff, or the end of the published
 * prices when that comes first. Candidates are the whole slots outside the high tariff that start after the
 * wake lead; the cheapest of them charge, ties go to the later slot.
 */
function planForceCharge(prices, now, state, soc) {
    const targetSoc = targetSocOf(state);
    const htStart = nextHighTariffStart(state[HT_KEY], now);
    if (htStart === null) return {targetSoc, blocked: 'No high tariff times, so there is no deadline'};
    const slot0 = Math.floor(now / SLOT_MS) * SLOT_MS;
    if (priceAt(prices, slot0) === null) return {targetSoc, blocked: 'No electricity prices for now'};
    let pricesEnd = slot0;
    while (priceAt(prices, pricesEnd) !== null) pricesEnd += SLOT_MS;
    const deadline = Math.min(htStart, pricesEnd);

    const slots = [];
    for (let t = slot0; t < deadline; t += SLOT_MS) {
        const candidate = t >= now + WAKE_LEAD_MS && t + SLOT_MS <= deadline && !overlapsHighTariff(state[HT_KEY], t);
        slots.push({t, p: priceAt(prices, t), candidate, charge: false, charged: 0});
    }
    const need = Math.max(0, (targetSoc - soc) / 100 * BATTERY_KWH);
    const n = Math.ceil(need / SLOT_KWH - 1e-9);
    slots.filter(s => s.candidate).sort((a, b) => a.p - b.p || b.t - a.t).slice(0, n).forEach(s => s.charge = true);

    let kwh = soc / 100 * BATTERY_KWH, charged = 0;
    const socs = slots.map(s => {
        if (s.charge) {
            s.charged = Math.max(0, Math.min(SLOT_KWH, need - charged, BATTERY_KWH - kwh));
            kwh += s.charged;
            charged += s.charged;
        }
        return kwh / BATTERY_KWH * 100;
    });
    return {targetSoc, deadline, byPrices: pricesEnd < htStart, slots, socs,
        finalSoc: socs.length ? socs[socs.length - 1] : soc};
}

function chargeBlocks(plan) {
    const blocks = [];
    plan.slots.filter(s => s.charge).forEach(s => {
        const last = blocks[blocks.length - 1];
        if (last && last.to === s.t) last.to = s.t + SLOT_MS;
        else blocks.push({from: s.t, to: s.t + SLOT_MS});
    });
    return blocks;
}

/** The switch is on in the form; the plan is drawn solid only once that is saved with the same inputs. */
function forceChargeOn(sheet) {
    return sheet.state[FC_KEY] === 'true';
}

function forceChargeSaved(sheet) {
    return sheet.state[FC_KEY] === sheet.loaded[FC_KEY];
}

/** The plan the server sends in the status: always computed, from the saved settings, not from the form. */
function currentPlan(sheet) {
    return planForceCharge(item.prices, MOCK.now, sheet.loaded, item.batSoc);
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
 * Price steps from the current hour to the end of the day of the deadline (to the end of today without a plan).
 * Lanes under the plot share its time axis: high tariff, feed-in priority and the charge slots.
 */
function inverterChartSvg(sheet, plan, now) {
    const {W, L, R, T, plotB, laneH, laneGap} = CH;
    const state = sheet.state;
    const prices = item.prices;
    const fipShown = item.exportAllowed === true;
    const fcOn = item.vpp && forceChargeOn(sheet) && !plan.blocked;
    const lanes = [{label: 'HT', key: 'ht'}];
    if (fipShown) lanes.push({label: 'Feed-in', key: 'fip'});
    if (fcOn) lanes.push({label: 'Charge', key: 'plan'});
    const laneTop = plotB + 6;
    const lanesBottom = laneTop + lanes.length * (laneH + laneGap) - laneGap;
    const H = lanesBottom + 26;

    const x0 = new Date(now).setMinutes(0, 0, 0);
    const dayStart = new Date(plan.deadline ?? now);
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
    // charge slots filled under the price line
    if (fcOn) {
        for (const sl of plan.slots.filter(sl => sl.charge)) {
            s += `<rect x="${x(sl.t) + .5}" y="${y(sl.p)}" width="${Math.max(0, x(sl.t + SLOT_MS) - x(sl.t) - 1)}" height="${y(0) - y(sl.p)}"
                fill="${CHARGE_FILL}" stroke="${CHARGE_COLOR}" stroke-width=".6" opacity="${planOpacity}"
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
    // projected SoC: flat (the battery sleeps below the target) and rising in the charge slots
    if (INV_CHART.showSoc && fcOn) {
        let sd = `M${x(now)} ${ySoc(item.batSoc)} `;
        plan.slots.forEach((sl, i) => {
            sd += `L${x(Math.min(sl.t + SLOT_MS, plan.deadline))} ${ySoc(plan.socs[i])} `;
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
        } else {
            chargeBlocks(plan).forEach(bl => {
                s += `<rect x="${x(bl.from)}" y="${ly}" width="${Math.max(1, x(bl.to) - x(bl.from))}" height="${laneH}" rx="2"
                    fill="${CHARGE_COLOR}" opacity="${planOpacity}"></rect>`;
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
        <text x="${x(plan.deadline) + 3}" y="${T + 8}" font-size="8" fill="${tColor}">until ${fmtClock(plan.deadline)} · ${plan.targetSoc} %</text>`;
    return `<svg viewBox="0 0 ${W} ${H}" role="img" aria-label="Electricity price with the tariff ranges and the charge slots"
        data-x0="${x0}" data-x1="${x1}" data-h="${H}" data-ymax="${yMax}">${s}</svg>`;
}

function inverterLiveHtml(it, sheet) {
    const plan = currentPlan(sheet);
    const fcOn = item.vpp && forceChargeOn(sheet) && !plan.blocked;
    const unsaved = forceChargeSaved(sheet) ? '' : ' (unsaved)';
    const fip = item.exportAllowed === true
        ? `<span><i style="background:#2e6fb7"></i>Feed-in priority</span>` : '';
    return `<div class="settings-group">
            <span class="settings-group-title">Electricity price</span>
            <div class="settings-chart">${inverterChartSvg(sheet, plan, MOCK.now)}<div class="settings-chart-tip" hidden></div></div>
            <div class="settings-legend"><span><i style="background:#3b5f8f;height:3px"></i>spot price</span>
                <span><i style="background:#c0392b"></i>High tariff</span>${fip}
                ${fcOn ? `<span><i style="background:${CHARGE_FILL};border:1px solid ${CHARGE_COLOR}"></i>charge${unsaved}</span>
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
        const i = item.vpp && forceChargeOn(sheet) && plan.slots ? plan.slots.findIndex(s => s.t === t) : -1;
        const parts = [`${fmtClock(t)}–${fmtClock(t + SLOT_MS)}`, `${kc(p)} Kč/kWh`];
        if (inRanges(sheet.state[HT_KEY], t)) parts.push('HT');
        if (i >= 0 && plan.slots[i].charge) parts.push('charge', `SoC ${Math.round(plan.socs[i])} %`);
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
    if (plan.blocked) return '';
    if (item.batSoc >= plan.targetSoc) {
        return `<p class="settings-hint" style="margin:8px 0 0">Battery is at ${item.batSoc} %, the target is
            ${plan.targetSoc} %: nothing to charge.</p>`;
    }
    const charges = plan.slots.filter(s => s.charge);
    if (!charges.length) {
        return `<p class="settings-hint" style="margin:8px 0 0">No whole slot outside the high tariff is left
            before ${fmtClock(plan.deadline)}.</p>`;
    }
    const kwh = charges.reduce((a, s) => a + s.charged, 0);
    const cost = charges.reduce((a, s) => a + s.charged * s.p, 0);
    return `<div class="settings-summary">
            <div><span class="settings-value">${SettingsSheet.fmtMin(charges.length * 15)} h</span><span class="settings-hint">charging</span></div>
            <div><span class="settings-value">${kc1(kwh)} kWh</span><span class="settings-hint">${item.batSoc} → ${Math.round(plan.finalSoc)} %</span></div>
            <div><span class="settings-value">≈ ${Math.round(cost)} Kč</span><span class="settings-hint">at spot price</span></div></div>`;
}

function forceChargeHint(plan) {
    if (plan.blocked) return plan.blocked;
    return `To ${plan.targetSoc} % by ${fmtWhen(plan.deadline)}${plan.byPrices ? ' (end of prices)' : ''}`;
}

// ---------------------------------------------------------------- dialog config

/** The real inverter settings with the chart instead of the 24 h timeline and a Force charge group. */
function mockInverterSettings() {
    const base = inverterSettings(item);
    const groups = [...base.groups];
    if (item.vpp) {
        const forceCharge = {title: 'Force charge', toggle: FC_KEY, hint: 'Charge from the grid before the next high tariff', fields: [
            {type: 'custom', key: 'inverter.forceCharge.plan', render: forceChargeSummaryHtml},
        ]};
        // right after High tariff, whose minimal SoC and reserve make the target
        groups.splice(groups.findIndex(g => g.title === 'High tariff') + 1, 0, forceCharge);
    }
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
// the switch needs a deadline and prices for now; the group hint tells the target and the deadline
const origRefresh = SettingsSheet.prototype.refresh;
SettingsSheet.prototype.refresh = function () {
    origRefresh.call(this);
    const sw = this.body.querySelector(`input[data-key="${FC_KEY}"]`);
    if (sw && this.state) {
        const plan = currentPlan(this);
        const blocked = !!plan.blocked && !sw.checked;
        sw.disabled = blocked;
        const hint = sw.closest('.settings-group').querySelector('.settings-label .settings-hint');
        hint.textContent = forceChargeHint(plan);
        hint.style.color = plan.blocked ? '#c0392b' : '';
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
    item.vpp = document.getElementById('mockVpp').checked;
    item.prices = mockPrices(document.getElementById('mockToday').checked, document.getElementById('mockPublished').checked);
}

function openDialog() {
    syncMock();
    SettingsSheet.open(mockInverterSettings(), item);
    SettingsSheet.current.showTab('settings');
}

['mockNow', 'mockSoc', 'mockToday', 'mockPublished'].forEach(id => document.getElementById(id).addEventListener('change', () => {
    syncMock();
    if (SettingsSheet.current) {
        SettingsSheet.current.liveHtml = null;
        SettingsSheet.itemDrawn(item);
        SettingsSheet.current.refresh();
    }
}));
// export and VPP change the groups, so the dialog is opened again
['mockExport', 'mockVpp'].forEach(id => document.getElementById(id).addEventListener('change', openDialog));
document.getElementById('mockOpen').addEventListener('click', openDialog);
// ?now=13:00&soc=50&published=0&today=0&vpp=0 presets the controls
const params = new URLSearchParams(location.search);
if (params.has('now')) document.getElementById('mockNow').value = params.get('now');
if (params.has('soc')) document.getElementById('mockSoc').value = params.get('soc');
if (params.get('published') === '0') document.getElementById('mockPublished').checked = false;
if (params.get('today') === '0') document.getElementById('mockToday').checked = false;
if (params.get('vpp') === '0') document.getElementById('mockVpp').checked = false;
openDialog();
// ?fc=1 flips the Force charge switch on (unsaved)
if (params.get('fc') === '1') {
    setTimeout(() => document.querySelector(`input[data-key="${FC_KEY}"]`).click(), 50);
}
