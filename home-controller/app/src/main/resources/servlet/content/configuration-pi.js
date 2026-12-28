'use strict';

function getFloorImages() {
    return ['img/1stFloor.jpg', 'img/2ndFloor.jpg'];
}

// wide view: in a window wider than tall, all floors side by side with the tools and columns of widgets
function isWideViewAllowed() {
    return true;
}

function getLouversComponents() {
    return [
        new LouversItem('lvKoupH', 530, 473, 1),
        new LouversItem('lvKrys', 530, 640, 1),
        new LouversItem('lvPata', 530, 823, 1),
        new LouversItem('lvMarek', 530, 1006, 1),

        new LouversItem('lvLoz1', 530, 1311, 1),
        new LouversItem('lvLoz2', 397, 1440, 1),
        new LouversItem('lvSat', 55, 1085, 1),
        new LouversItem('lvPrc', 55, 1325, 1),

        new LouversItem('lvKuch', 510, 809, 0),
        new LouversItem('lvOb1', 510, 978, 0),
        new LouversItem('lvOb2', 510, 1121, 0),
        new LouversItem('lvOb3', 510, 1285, 0),

        new LouversItem('lvOb4', 360, 1430, 0),
        new LouversItem('lvOb5', 65, 1286, 0),
        new LouversItem('lvOb6', 65, 882, 0),
        new LouversItem('lvKoupD', 65, 510, 0),

        new LouversItem('lvCh1', 55, 850, 1),
        new LouversItem('lvCh2', 55, 512, 1),
        new LouversItem('lvVrt1', 260, 118, 1),
        new LouversItem('lvVrt2', 370, 50, 1),
        new LouversItem('lvVrt3', 530, 298, 1),
    ];
}

function getPwmLightComponents() {
    return [
        new PwmLightItem('pwmKuLi', 400, 650, 0),
        new PwmLightItem('pwmKch1', 410, 759, 0),
        new PwmLightItem('pwmKch2', 382, 708, 0),
        new PwmLightItem('pwmKch3', 335, 731, 0),
        new PwmLightItem('pwmKch4', 268, 686, 0),
        new PwmLightItem('pwmKch5', 285, 808, 0),
        new PwmLightItem("pwmJid1", 250, 880, 0),
        new PwmLightItem("pwmJid2", 142, 896, 0),
        new PwmLightItem("pwmJid3", 205, 962, 0),
        new PwmLightItem("pwmJdl", 382, 891, 0),
        new PwmLightItem('pwmOb1', 375, 1338, 0),
        new PwmLightItem('pwmOb2', 337, 1303, 0),
        new PwmLightItem('pwmOb3', 402, 1269, 0),
        new PwmLightItem('pwmOb4', 380, 1199, 0),
        new PwmLightItem('pwmOb5', 427, 1112, 0),
        new PwmLightItem('pwmOb6', 390, 1037, 0),
        new PwmLightItem('pwmOb7', 260, 1340, 0),
        new PwmLightItem('pwmOb8', 236, 1269, 0),
        new PwmLightItem('pwmOb9', 217, 1217, 0),
        new PwmLightItem('pwmOb10', 160, 1135, 0),
        new PwmLightItem('pwmOb11', 270, 1157, 0),
        new PwmLightItem('pwmOb12', 185, 1276, 0),
        new PwmLightItem('pwmOb13', 189, 1327, 0),
        new PwmLightItem('pwmPrd1', 407, 408, 0),
        new PwmLightItem('pwmPrd2', 361, 283, 0),
        new PwmLightItem('pwmPrd3', 189, 158, 0),
        new PwmLightItem('pwmZadD', 390, 544, 0),
        new PwmLightItem('pwmChoD', 266, 517, 0),
        new PwmLightItem('pwmKpD', 153, 489, 0),
        new PwmLightItem('pwmKpDZrc', 189, 544, 0),
        new PwmLightItem('pwmSpjz', 206, 328, 0),
        // new PwmLightItem('sklepL', 518, 345, 0),
        // new PwmLightItem('sklepP', 567, 350, 0),
        new PwmLightItem('pwmG2', 45, 210, 1),
        new PwmLightItem('pwmG1', 65, 150, 1),
        new PwmLightItem('pwmG3', 25, 270, 1),
        new PwmLightItem('pwmTrs', 550, 595, 0),
        new PwmLightItem('pwmDrv', 130, 1459, 0),
        new PwmLightItem('pwmSchd', 57, 760, 0),

        new PwmLightItem('pwmVchH', 167, 97, 1),
        new PwmLightItem('pwmVrt1', 342, 207, 1),
        new PwmLightItem('pwmVrt2', 436, 207, 1),
        new PwmLightItem('pwmZadH', 196, 289, 1),
        new PwmLightItem('pwmPuda', 220, 30, 1),
        new PwmLightItem('pwmChSch', 137, 564, 1),
        new PwmLightItem('pwmChP', 208, 564, 1),
        new PwmLightItem('pwmKpH', 373, 446, 1),
        new PwmLightItem('pwmKpHZrc', 349, 516, 1),
        new PwmLightItem('pwmKry', 349, 636, 1),
        new PwmLightItem('pwmPata', 349, 830, 1),
        new PwmLightItem('pwmMarek', 349, 1039, 1),
        new PwmLightItem('pwmLozM', 309, 1280, 1),
        new PwmLightItem('pwmLozV', 431, 1280, 1),
        new PwmLightItem('pwmPrac', 167, 1324, 1),
        new PwmLightItem('pwmSat', 194, 1128, 1),
        new PwmLightItem('pwmWc', 134, 953, 1),
    ];
}

function getSensorComponents() {
    return [
        new PirItem('pirPrdDv', 378, 376, 0),
        new PirItem('pirPrdPr', 378, 227, 0),
        new PirItem('pirSch', 133, 797, 0),
        new PirItem('pirJid', 456, 726, 0),
        new PirItem('pirObyv', 449, 1009, 0),
        new PirItem('pirChD', 256, 552, 0),
        new PirItem('pirKoupD', 187, 493, 0),
        new PirItem('pirSpa', 229, 353, 0),
        new PirItem('pirZadD', 428, 548, 0),

        new PirItem('pirVchH', 165, 48, 1),
        new PirItem('pirChWc', 179, 794, 1),
        new PirItem('pirCh', 179, 563, 1),
        new PirItem('pirWc', 131, 919, 1),
        new PirItem('pirZadHVch', 179, 232, 1),
        new PirItem('pirZadHCh', 179, 346, 1),
        new PirItem('pirChMa', 207, 946, 1),

        new SensorItem('mgntGH', 18, 61, 1),
        new SensorItem('mgntGD', 18, 117, 1),
        new SensorItem('mgntCrpd', 438, 376, 0),

        new SensorItem('pisD', 0, 0, 0),
        new SensorItem('pisH', 0, 0, 1),
    ];
}

function getFloorHeaterComponents() {
    return ['pdlKoupH', 'pdlKrys', 'pdlPata', 'pdlMarek', 'pdlLoz', 'pdlPrc2', 'pdlChH', 'pdlVrt', 'pdlObyv', 'pdlKoupD', 'pdlChD']
        .map(id => new FloorHeaterItem(id));
}

function getInfraHeaters() {
    let secondaryHeater = new SecondaryInfraHeaterItem('zaricKoupelnaHore2Trubice', 445, 520, 1);
    return [
        new InfraHeaterItem('zaricKoupelnaHore1Trubice', secondaryHeater),
        secondaryHeater
    ];
}

function getComponents() {
    return [
        new StairsItem('stairsUp', 127, 690, 0, 1, '▲'),
        new StairsItem('stairsDown', 127, 690, 1, 0, '▼'),

        new AirValveItem('vlVrt', 450, 330, 1),
        new AirValveItem('vlPrc', 132, 1254, 1),
        new AirValveItem('vlKoupD', 172, 433, 0),
        new AirValveItem('vlObyv45', 450, 1380, 0),
        new AirValveItem('vlObyv23', 450, 1193, 0),
        new AirValveItem('vlJid', 450, 980, 0),
        new AirValveItem('vlMarek', 450, 1068, 1),
        new AirValveItem('vlPata', 450, 726, 1),
        new AirValveItem('vlKoupH', 450, 515, 1),

        new LightItem('svSklepLevy', 510, 500, 0),
        new LightItem('svSklepPravy', 565, 500, 0),
        new LightItem('svLampaLozniceLeva', 275, 1280 + 50, 1),
        new LightItem('svLampaLoznicePrava', 275, 1280 - 50, 1),

        new GarageItem('garage', 55, 70, 1),
    ].concat(getLouversComponents(), getPwmLightComponents(), getSensorComponents(), getInfraHeaters());
}

function getToolbarItems() {
    return [
        new ToolBarItem('lightToggle', function (x, y, svg) {
            PwmLightItem.drawLightIcon(svg, x - 10, y, 0);
            PwmLightItem.drawLightIcon(svg, x + 10, y, .75);
        }, [PwmLightItem.name, LightItem.name, InfraHeaterItem.name, StairsItem.name], 'toggle'),

        new ToolBarItem('lightPlus', function (x, y, svg) {
            PwmLightItem.drawLightIcon(svg, x, y, .66);
            drawLightToolSign(svg, x, y, true);
        }, [PwmLightItem.name, LightItem.name, InfraHeaterItem.name, StairsItem.name], 'plus'),

        new ToolBarItem('lightMinus', function (x, y, svg) {
            PwmLightItem.drawLightIcon(svg, x, y, .25);
            drawLightToolSign(svg, x, y, false);
        }, [PwmLightItem.name, LightItem.name, InfraHeaterItem.name, StairsItem.name], 'minus'),

        new ToolBarItem('lightFull', function (x, y, svg) {
            PwmLightItem.drawLightIcon(svg, x, y, 1);
        }, [PwmLightItem.name, LightItem.name, InfraHeaterItem.name, StairsItem.name], 'full'),

        new ToolBarItem('lightOff', function (x, y, svg) {
            PwmLightItem.drawLightIcon(svg, x, y, 0);
        }, [PwmLightItem.name, LightItem.name, InfraHeaterItem.name, StairsItem.name], 'off'),

        new ToolBarItem('louversUp', function (x, y, svg) {
            LouversItem.drawIcon(svg, x, y, .3, 0, 50, 60)
        }, [LouversItem.name, GarageItem.name, StairsItem.name], 'up'),

        new ToolBarItem('louversOutshine', function (x, y, svg) {
            LouversItem.drawIcon(svg, x, y, 1, 0, 50, 60);
        }, [LouversItem.name, GarageItem.name, StairsItem.name], 'outshine'),

        new ToolBarItem('louversDown', function (x, y, svg) {
            LouversItem.drawIcon(svg, x, y, 1, 1, 50, 60);
        }, [LouversItem.name, GarageItem.name, StairsItem.name], 'blind'),

        new ToolBarItem('valveToggle', function (x, y, svg) {
            AirValveItem.drawIcon(svg, x + 10, y - 5, 1, 'red');
            AirValveItem.drawIcon(svg, x - 10, y + 5, 0, 'green');
        }, [AirValveItem.name, StairsItem.name], 'toggle')
    ];
}

// photo frame of the wall tablet (page /tablet), times in seconds
function getPhotoFrameConfig() {
    return {
        idleSeconds: 60,        // without a touch before the web UI turns into the photo frame
        photoSeconds: 30,       // time per photo
        controlsSeconds: 5,     // how long the caption and the buttons stay after a tap
        dayRefillDistance: 5,   // day view: next batch when this close to an end of the ready photos
        dayReturnSeconds: 60,   // day view: back to the random slideshow without a touch
        shareSeconds: 60,       // how long the QR code with the download link of a photo stays
        cameraSeconds: 60,      // door camera opened by a button: back to the view under it without a touch
    };
}

function getAdditionalToolbars() {
    return [
        new HvacItem(),
        new WaterPumpItem(),
        new InverterItem(),
        new EPriceItem(),
        new RecuperationItem(),
        new BoilerItem(),
        new RobonectItem(),
    ]
}

// wide view: ids of the widgets by column, top to bottom; a widget not named here goes to the last column
function getWideWidgetColumns() {
    return [
        ['inverter', 'eprice', 'boiler'],
        ['hvac', 'futura', 'wpump', 'robonect'],
    ];
}