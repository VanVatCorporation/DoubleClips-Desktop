package com.vanvatcorporation.doubleclips.ui.components;

import javafx.scene.AccessibleRole;
import javafx.scene.Group;
import javafx.scene.control.Label;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.paint.CycleMethod;
import javafx.scene.paint.LinearGradient;
import javafx.scene.paint.Stop;
import javafx.scene.shape.SVGPath;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.scene.text.Text;
import javafx.scene.transform.Affine;
import javafx.scene.transform.Scale;
import javafx.scene.transform.Translate;

/**
 * A plan's name as its logo, the same in every Van Vat product: the feather V, whose feather reaches over the first letter, then the name in
 * the metal of the plan. Free is iron grey, Personal bronze, Pro silver, Business gold. Follows the theme.
 */
public final class PlanLogo extends Region {
    private static final String FEATHER = "M235.03 360.74C235.01 360.39 234.47 359.9 234.46 359.38C234.29 352.36 239.75 338.11 242.1 331.12C260.33 277.03 289.36 226.19 323.82 180.82C333.78 167.72 344.27 154.96 354.94 142.44C359.72 136.84 365.68 131.12 369.6 125.51C331.91 157.64 301.35 198.73 275.59 240.75C270.22 249.51 265.42 258.75 260.74 267.91C259.11 271.1 254.08 282.92 252.4 284.8C252.05 285.19 251.26 285.12 251.05 285.36C250.9 285.09 250.15 284.97 249.92 284.46C247.81 279.78 247.48 272.99 246.87 267.91C243.17 236.75 253.46 205.74 268.58 178.87C271.1 174.38 278.03 161.79 281.95 159.13C282.23 158.95 282.68 159.2 282.94 158.99C284.46 168.38 283.06 178.36 285.48 187.97C287.54 179.5 288.12 169.77 290.87 161.03C297.07 141.39 309.48 126.07 325.09 112.97C329.72 109.08 334.24 105.2 339.54 102.97C338.93 110.55 336.56 118.2 336.81 126C341.53 116.57 344.63 105.62 351.99 97.26C356.59 92.04 361.93 87.36 367.91 83.76C385.54 73.12 426.88 60.55 447.02 63.48C446.87 63.77 447.15 64.43 446.88 64.92C444.91 68.43 441.58 71.33 439.3 74.68C436.34 79.03 433.97 83.96 431.82 88.75C420.97 112.92 422.86 128.23 397.87 144.22C391.16 148.52 383 151.74 376.81 155.76C383.22 155.52 389.7 154.22 395.76 151.97C399.21 150.68 403.54 147.51 407.2 147.24C407.52 147.22 407.77 147.69 408.09 147.63C404.92 157.8 398.79 168.15 392.95 177.21C378.11 200.25 361.03 216.92 335.7 228.08C330.09 230.55 324.12 232.29 318.45 234.48C327.22 235.42 337.15 234.17 345.76 231.38C349.42 230.19 353.06 227.77 356.8 227C357.3 226.9 357.93 227.32 358.22 227.28C348.68 248.16 320.48 272.71 300.31 283.53C295.15 286.31 289.95 288.76 284.42 290.73C280.58 292.1 276.3 293 272.69 294.91C271.22 295.69 270.09 296.83 269.21 298.22C263.66 306.97 259.57 320.68 256.24 330.62C251.9 343.58 249.43 355.84 235.03 360.74Z";
    private static final double UNITS = 136, LEFT = 180, TOP = 105;      // the drawing: units in one text size, its corner

    private final SVGPath stem = new SVGPath(), feather = new SVGPath();
    private final Text letters = new Text();
    /** Never seen: its text colour is the theme's, which says whether that is a dark one. */
    private final Label probe = new Label();
    private final double em;
    private String key = "";

    public PlanLogo(double size) {
        em = size;
        stem.setContent("M184 201 L223 201 L268 306 Q262 332 250 357 Z");
        feather.setContent(FEATHER);
        feather.getTransforms().add(new Affine(.86004, -.00027, 62.96, .00027, .86004, 52.285));
        Group mark = new Group(stem, feather);
        mark.getTransforms().addAll(new Scale(em / UNITS, em / UNITS), new Translate(-LEFT, -TOP));
        letters.setFont(Font.font(Font.getDefault().getFamily(), FontWeight.BOLD, em));
        letters.setX(em * 1.29);
        letters.setY(em * 1.89);
        probe.setStyle("-fx-text-fill: -color-fg-default;");
        probe.setVisible(false);
        probe.textFillProperty().addListener((o, a, b) -> paint());
        for (javafx.scene.Node n : new javafx.scene.Node[]{mark, letters, probe}) n.setManaged(false);
        getChildren().addAll(mark, letters, probe);
        setAccessibleRole(AccessibleRole.TEXT);
        setMinSize(USE_PREF_SIZE, USE_PREF_SIZE);
        setMaxSize(USE_PREF_SIZE, USE_PREF_SIZE);
    }

    /** {@code key}: the plan; {@code plan}: what the server calls it. */
    public void set(String key, String plan) {
        this.key = key == null ? "" : key;
        String name = plan == null ? "" : plan.startsWith("VanVat ") ? plan.substring(7) : plan;
        letters.setText(name);
        setAccessibleText("VanVat " + name);
        setPrefSize(Math.ceil(em * 1.29 + Math.max(letters.getLayoutBounds().getWidth(), em * .68)), Math.ceil(em * 2.15));
        paint();
    }

    private void paint() {
        boolean dark = !(probe.getTextFill() instanceof Color c) || c.getBrightness() > .5;
        String tone;
        String[] metal;
        switch (key) {
            case "personal": tone = dark ? "#DDA06B" : "#8C5426"; metal = new String[]{tone}; break;
            case "pro": tone = dark ? "#D5DEEA" : "#475A73"; metal = dark ? new String[]{"#B9C6D6", "#FFFFFF", "#B9C6D6"} : new String[]{"#475A73", "#5F7390", "#475A73"}; break;
            case "business": tone = dark ? "#F2C94C" : "#8A6200"; metal = dark ? new String[]{"#E0AB1E", "#F2C94C", "#FFFBE6", "#F2C94C", "#E0AB1E"} : new String[]{"#855C00", "#A27103", "#C28E0C", "#A27103", "#855C00"}; break;
            default: tone = dark ? "#8A8C90" : "#56585C"; metal = new String[]{tone};
        }
        double from = letters.getX();
        letters.setFill(metal.length == 1 ? Color.web(tone) : gradient(from, 0, from + letters.getLayoutBounds().getWidth(), 0, metal));
        stem.setFill(!key.equals("business") ? Color.web(tone) : new LinearGradient(184, 201, 290, 330, false, CycleMethod.NO_CYCLE,
                new Stop(.1, Color.web(tone)), new Stop(.45, Color.web(dark ? "#FFF3BF" : "#D9A520")), new Stop(.85, Color.web(tone))));
        // in the feather's own units: its matrix comes on top
        feather.setFill(gradient((446.6 - 62.96) / .86004, (86.8 - 52.285) / .86004, (199.8 - 62.96) / .86004, (294 - 52.285) / .86004, dark
                ? new String[]{"#F0ABFC", "#C4B5FD", "#A5F3FC", "#7DD3FC", "#DBEAFE"} : new String[]{"#B455B8", "#797DC6", "#5BBBD7", "#407BCE", "#3353BD"}));
    }

    private static LinearGradient gradient(double x1, double y1, double x2, double y2, String[] colors) {
        Stop[] stops = new Stop[colors.length];
        for (int i = 0; i < stops.length; i++) stops[i] = new Stop(i / (stops.length - 1.0), Color.web(colors[i]));
        return new LinearGradient(x1, y1, x2, y2, false, CycleMethod.NO_CYCLE, stops);
    }
}
