'use strict';

// a refresh is a key sequence on the boiler display, the widget shows no data until it is done
const BOILER_REFRESH_PENDING_MS = 20_000;

const BOILER_TIMES_KEY = 'boiler.times';
const BOILER_HEATING_FILL = 'rgba(196, 106, 18, .28)';

// chartLabel: the short name of the lane in the price chart
const BOILER_SETTINGS = {
    title: 'Boiler',
    details: {optionKeys: [], render: boilerDetailsHtml, bind: bindBoilerDetails},
    lanes: [
        {key: BOILER_TIMES_KEY, label: 'Heating', color: '#c46a12', chartLabel: 'Heating'},
        {key: 'inverter.manager.high.tariff.times', label: 'High tariff', color: '#b8bfba', readOnly: true, chartLabel: 'HT'},
    ],
    groups: [
        {title: 'Temperature', fields: [
            {type: 'stepper', key: 'boiler.target.temp', label: 'Target', hint: 'Allowed 38–60 °C', step: 1, min: 38, max: 60, unit: '°C'},
        ]},
        {title: 'Operating times', hint: 'The heat pump heats water only in these ranges', fields: [
            {type: 'ranges', key: BOILER_TIMES_KEY},
        ]},
        {title: 'Options', hint: 'One-shot, cleared when the boiler turns off after the operating time', fields: [
            {type: 'switch', key: 'boiler.disinfect', label: 'Disinfection', hint: 'Heat to 60 °C instead of the target'},
            {type: 'switch', key: 'boiler.eheat', label: 'Electric heater', hint: 'Also turn on the electric heater'},
        ]},
    ],
};

/**
 * The dialog with the price chart instead of the timeline where the page has the electricity price widget.
 */
function boilerSettings() {
    if (!priceChartAvailable()) {
        return BOILER_SETTINGS;
    }
    // the chart needs no boiler data, so it stays while the state is read again
    return {...BOILER_SETTINGS, timeline: false,
        live: {render: boilerPriceLiveHtml, bind: bindBoilerPriceLive, needsData: false}};
}

class BoilerItem extends AdditionalSvgToolItem {
    constructor() {
        super('boiler', 43)
        this.targetTemp = undefined;
        this.t5U = undefined;
        this.t5L = undefined;
        this.t3 = undefined;
        this.t4 = undefined;
        this.tP = undefined;
        this.th = undefined;
        this.on = undefined;
        this.hot = undefined;
        this.eHeat = undefined;
        this.pump = undefined;
        this.vacation = undefined;
    }

    onCanvasCreatedImpl() {
        this.openSettingsOnClick(boilerSettings);

        const s = 14;
        let y = 4;
        const step = 19;
        let items = [];
        let x = 4 - step;
        items.push(this.onOffIcon = this.svg.image('img/onOff.svg').size(s, s).move(x += step, y));
        this.createHideBox(this.onOffIcon);
        items.push(this.pumpIcon = this.svg.image('img/pump.svg').size(s, s).move(x += step, y));
        this.createHideBox(this.pumpIcon);
        items.push(this.eHeatIcon = this.svg.image('img/eHeat.svg').size(s, s).move(x += step, y));
        this.createHideBox(this.eHeatIcon);
        items.push(this.palmIcon = this.svg.image('img/palm.svg').size(s, s).move(x += step, y));
        this.createHideBox(this.palmIcon);

        y += step;
        items.push(this.tempIcon = this.svg.image('img/tempIcon.svg').size(s, s).move(1, y + 2));
        items.push(this.textCurrentTemp = this.svg.text('??/?? °C').move(19, y).font(this.baseFont));
        items.push(this.textTargetTemp = this.svg.text('??').move(80, y).font(this.baseFont));

        this.showOnData.push(...items);
        this.hideOnNoData.push(...items);
    }

    drawImpl() {
        this.textCurrentTemp.text(this.t5U + '/' + this.t5L + ' °C');
        this.setTextWithArrows(this.textTargetTemp, '▶' + this.targetTemp);
        this.setVisibility(this.onOffIcon.hideBox, !this.on);
        this.setVisibility(this.pumpIcon.hideBox, !this.pump);
        this.setVisibility(this.eHeatIcon.hideBox, !this.eHeat);
        this.setVisibility(this.palmIcon.hideBox, !this.vacation);
    }
}

function boilerTileHtml(label, sensor, temp) {
    return `<div class="settings-tile"><span>${label}<span class="settings-hint">${sensor}</span></span>
        <span class="settings-value">${temp} °C</span></div>`;
}

/**
 * Details tab: water temperatures in the tank and the heat pump sensors.
 */
function boilerDetailsHtml(item) {
    return `<div class="settings-group">
            <span class="settings-group-title">Water</span>
            <div class="settings-water">
                <span class="settings-tank" aria-hidden="true"><i></i><i></i></span>
                <div class="settings-temps">
                    <div class="settings-row"><span class="settings-label">Upper<span class="settings-hint">T5U</span></span>
                        <span class="settings-temp-big">${item.t5U} °C</span></div>
                    <div class="settings-row"><span class="settings-label">Lower<span class="settings-hint">T5L</span></span>
                        <span class="settings-temp-big">${item.t5L} °C</span></div>
                    <div class="settings-row"><span class="settings-label settings-muted">Target</span>
                        <span class="settings-value">${item.targetTemp} °C</span></div>
                </div>
            </div>
        </div>
        <div class="settings-group">
            <span class="settings-group-title">Heat pump</span>
            <div class="settings-tiles">
                ${boilerTileHtml('Outdoor air', 'T4', item.t4)}
                ${boilerTileHtml('Evaporator', 'T3', item.t3)}
                ${boilerTileHtml('Discharge', 'TP', item.tP)}
                ${boilerTileHtml('Suction', 'Th', item.th)}
            </div>
        </div>
        <div class="settings-group">
            <div class="settings-row"><span class="settings-label">Read the state again
                <span class="settings-hint">Goes through the boiler display, takes about 15 s</span></span>
                <button type="button" class="settings-btn settings-boiler-refresh" ${boilerRefreshPending(item) ? 'disabled' : ''}>
                    ${boilerRefreshPending(item) ? 'Refreshing…' : 'Refresh'}</button></div>
        </div>`;
}

function boilerRefreshPending(item) {
    return item.refreshRequestedAt !== undefined && Date.now() - item.refreshRequestedAt < BOILER_REFRESH_PENDING_MS;
}

function bindBoilerDetails(el, sheet) {
    const button = el.querySelector('.settings-boiler-refresh');
    button.addEventListener('click', () => {
        const item = sheet.item;
        item.refreshRequestedAt = Date.now();
        BaseItem._send(`/rest/boiler/action?id=${item.id}&action=refresh`);
        sheet.renderDetails();
        setTimeout(() => sheet.renderDetails(), BOILER_REFRESH_PENDING_MS);
    });
}

// ---------------------------------------------------------------- price chart

/**
 * The area between the price line and zero from a to b, as far as the prices are known.
 */
function boilerHeatingAreaSvg(c, a, b) {
    let d = '';
    let end = a;
    for (let t = Math.floor(a / PRICE_CHART_SLOT_MS) * PRICE_CHART_SLOT_MS; t < b; t += PRICE_CHART_SLOT_MS) {
        const p = priceChartPriceAt(c.prices, t);
        if (p === null) break;
        end = Math.min(b, t + PRICE_CHART_SLOT_MS);
        d += `L${c.x(Math.max(a, t))} ${c.y(p)} L${c.x(end)} ${c.y(p)} `;
    }
    return d ? `<path d="M${c.x(a)} ${c.y(0)} ${d}L${c.x(end)} ${c.y(0)} Z" fill="${BOILER_HEATING_FILL}"></path>` : '';
}

/**
 * Prices from today's midnight to the end of the last day with prices, so every daily range is seen whole. The
 * heating ranges of the form are filled under the price line; the lanes are those of the dialog.
 */
function boilerPriceLiveHtml(item, sheet) {
    if (!sheet.state) return '';
    // whole minutes, so the chart is drawn again only when something changed
    const now = Math.floor(Date.now() / 60_000) * 60_000;
    const prices = priceChartPrices();
    const x0 = new Date(now).setHours(0, 0, 0, 0);
    const lastPrice = prices && prices.values.length ? prices.values[prices.values.length - 1].time : now;
    const x1 = new Date(Math.max(now, lastPrice)).setHours(24, 0, 0, 0);
    const lanes = sheet.cfg.lanes.map(l => ({label: l.chartLabel, color: l.color,
        blocks: priceChartRangesAbsolute(sheet.state[l.key], x0, x1)}));
    const heating = priceChartRangesAbsolute(sheet.state[BOILER_TIMES_KEY], x0, x1);
    const svg = priceChartSvg({now, x0, x1, lanes, tickHours: x1 - x0 > 24 * 3_600_000 ? 6 : 4,
        label: 'Electricity price with the heating and the tariff ranges',
        under: c => heating.map(([a, b]) => boilerHeatingAreaSvg(c, a, b)).join('')});
    const legend = sheet.cfg.lanes
        .map(l => `<span><i style="background:${l.color}"></i>${l.label}${l.readOnly ? ' (read-only)' : ''}</span>`)
        .join('');
    return `<div class="settings-group">
            <span class="settings-group-title">Electricity price</span>
            <div class="settings-chart">${svg}<div class="settings-chart-tip" hidden></div></div>
            <div class="settings-legend"><span><i style="background:${PRICE_CHART_COLOR};height:3px"></i>spot price</span>${legend}</div>
        </div>`;
}

function bindBoilerPriceLive(el, sheet) {
    bindPriceChartTip(el, t => sheet.cfg.lanes
        .filter(l => priceChartRangesAbsolute(sheet.state[l.key], t, t + PRICE_CHART_SLOT_MS).length)
        .map(l => l.chartLabel));
}
