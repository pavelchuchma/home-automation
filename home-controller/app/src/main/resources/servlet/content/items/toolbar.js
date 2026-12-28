'use strict';

class Toolbar {
    constructor(containerId) {
        this.items = getToolbarItems();
        this.selectedItem = this.items[0];

        this.width = 110;
        this.height = 0;
        for (const item of this.items) {
            item.top = this.height;
            this.height += item.height;
        }
        // the view box keeps the drawing coordinates when the page changes the size of the toolbar
        this.svg = SVG().addTo('#' + containerId).size(this.width, this.height).viewbox(0, 0, this.width, this.height);
        this.svg.rect(this.width, this.height).fill('lightgray').stroke({width: 1, color: 'black'});
        for (const item of this.items) {
            this.#createItem(this.svg, item, item.top, this.width);
        }
        this.#setSelected(this.selectedItem, true);
    }

    /**
     * Menu icon in the bottom right corner navigating to the given page. The click does not select the tool below
     * it.
     */
    createMenuIcon(url) {
        const svg = this.svg;
        const width = svg.width();
        const height = svg.height();
        const menu = svg.group().css('cursor', 'pointer');
        menu.rect(20, 20).move(width - 20, height - 20).fill('transparent');
        menu.text('☰').move(width - 15, height - 18).font({fill: 'black', family: 'Arial', size: 14});
        menu.on('click', e => {
            e.stopPropagation();
            window.location = url;
        });
    }

    #createItem(svg, item, top, width) {
        const border = 2;
        const group = svg.group().css('cursor', 'pointer');
        item.toolbarBackground = group.rect(width - 2 * border, item.height - 2 * border).move(border, top + border)
            .stroke({width: 1, color: 'lightgray'});
        this.#setSelected(item, false);
        item.drawFunction(width / 2, top + item.height / 2, group);
        group.on('click', () => this.#select(item));
    }

    #select(item) {
        if (this.selectedItem !== item) {
            this.#setSelected(this.selectedItem, false);
            this.selectedItem = item;
            this.#setSelected(this.selectedItem, true);
        }
    }

    #setSelected(item, selected) {
        item.toolbarBackground.fill((selected) ? '#FF7B2B' : 'lightgray');
    }

    getCurrent() {
        return this.selectedItem;
    }
}
