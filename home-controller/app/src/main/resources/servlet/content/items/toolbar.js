'use strict';

class Toolbar {
    /**
     * @param useColumns places each item into its wideColumn; all items share one column otherwise
     */
    constructor(containerId, useColumns = false) {
        this.items = getToolbarItems();
        this.selectedItem = this.items[0];

        const width = 110;
        const columnHeights = [];
        for (const item of this.items) {
            item.column = useColumns ? item.wideColumn : 0;
            item.top = columnHeights[item.column] ?? 0;
            columnHeights[item.column] = item.top + item.height;
        }
        // one SVG per column, the container sets the gap between them
        this.columns = columnHeights.map(height => {
            const svg = SVG().addTo('#' + containerId).size(width, height);
            svg.rect(width, height).fill('lightgray').stroke({width: 1, color: 'black'});
            return svg;
        });
        for (const item of this.items) {
            this.#createItem(this.columns[item.column], item, item.top, width);
        }
        this.#setSelected(this.selectedItem, true);
    }

    /**
     * Menu icon in the bottom right corner of the first column navigating to the given page. The click does not
     * select the tool below it.
     */
    createMenuIcon(url) {
        const svg = this.columns[0];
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
