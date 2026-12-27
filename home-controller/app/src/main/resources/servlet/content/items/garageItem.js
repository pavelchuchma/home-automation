'use strict';

/**
 * Garage door, driven by the louvers tools 'up' and 'blind'. Unlike louvers it acts only on a click into its icon.
 */
class GarageItem extends LouversItem {
    static WIDTH = 100;
    static HEIGHT = 80;
    static PANEL_HEIGHT = 20;
    // a finger is wider than the icon in a small plan
    static HIT_MARGIN = 15;
    static NOT_CLOSED_COLOR = '#FF7B2B';

    draw(svg) {
        const w = GarageItem.WIDTH;
        const h = GarageItem.HEIGHT;
        const left = this.x - w / 2;
        const top = this.y - h / 2;
        const closed = this.pos === 1;
        svg.rect(w, h).move(left, top).fill('white')
            .stroke(closed ? {width: 2, color: 'black'} : {width: 5, color: GarageItem.NOT_CLOSED_COLOR});

        if (!(this.pos >= 0)) {
            drawCenteredText(svg, '?', this.x, this.y, h * .6, 'gray');
            return;
        }
        // the door hangs from the top, its bottom edge is the position
        const doorHeight = h * this.pos;
        if (doorHeight > 0) {
            svg.rect(w, doorHeight).move(left, top).fill('lightgray').stroke({width: 2, color: 'black'});
            for (let y = doorHeight - GarageItem.PANEL_HEIGHT; y > 0; y -= GarageItem.PANEL_HEIGHT) {
                svg.line(left, top + y, left + w, top + y).stroke({width: 2, color: 'black'});
            }
        }
    }

    isHit(x, y) {
        return Math.abs(x - this.x) <= GarageItem.WIDTH / 2 + GarageItem.HIT_MARGIN
            && Math.abs(y - this.y) <= GarageItem.HEIGHT / 2 + GarageItem.HIT_MARGIN;
    }

    doAction(action) {
        // the other louvers tools hit the icon too, so that their click does not go to the louvers nearby
        this.sent = action === 'up' || action === 'blind';
        if (this.sent) {
            BaseItem._send(`/rest/garage/action?id=${this.id}&action=${action}`);
        }
    }

    afterAction(svg) {
        if (this.sent) {
            super.afterAction(svg);
        }
    }
}
