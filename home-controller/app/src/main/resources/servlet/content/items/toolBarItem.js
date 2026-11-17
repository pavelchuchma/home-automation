'use strict';

class ToolBarItem {
    /**
     * @param wideColumn toolbar column of the item in the wide view
     */
    constructor(id, drawFunction, applicableOn, onClickAction, wideColumn = 0, height = 100) {
        this.id = id;
        this.drawFunction = drawFunction;
        this.applicableOn = applicableOn;
        this.onClickAction = onClickAction;
        this.wideColumn = wideColumn;
        this.height = height;
    }

    isApplicable(item) {
        return this.applicableOn.includes(item.constructor.name);
    }
}