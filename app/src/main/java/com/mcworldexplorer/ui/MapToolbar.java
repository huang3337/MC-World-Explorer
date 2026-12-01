package com.mcworldexplorer.ui;

import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.layout.FlowPane;

/** Keep the resources entry in Tools when the full row would wrap. */
public final class MapToolbar extends FlowPane {
    private Button resources;
    private MenuButton tools;
    private ComboBox<?> dimension;
    private double expandedDimensionWidth;

    void configure(Button resources, MenuButton tools, MenuItem item, ComboBox<?> dimension) {
        this.resources = resources;
        this.tools = tools;
        this.dimension = dimension;
        expandedDimensionWidth = dimension.getPrefWidth();
        resources.managedProperty().bind(resources.visibleProperty());
        item.visibleProperty().bind(resources.visibleProperty().not());
        item.disableProperty().bind(resources.disableProperty());
    }

    @Override
    protected double computePrefHeight(double forWidth) {
        if (resources != null && forWidth >= 0) {
            double availableWidth = snapSizeX(forWidth);
            double fullWidth = measureFullWidth();
            if (fullWidth <= availableWidth) {
                return singleRowHeight(true);
            }
            double compactWidth = fullWidth - snapSizeX(resources.prefWidth(-1)) - snapSpaceX(getHgap());
            double maxShrink = Math.max(0,
                    snapSizeX(expandedDimensionWidth) - snapSizeX(Math.max(0, dimension.getMinWidth())));
            if (compactWidth - maxShrink <= availableWidth) {
                return singleRowHeight(false);
            }
        }
        return super.computePrefHeight(forWidth);
    }

    @Override
    protected void layoutChildren() {
        if (resources != null) {
            double availableWidth = getWidth();
            double fullWidth = measureFullWidth();
            boolean fits = fullWidth <= availableWidth;
            if (!fits && resources.isFocused()) {
                tools.requestFocus();
            }
            if (resources.isVisible() != fits) {
                resources.setVisible(fits);
            }
            double targetDimensionWidth;
            if (fits) {
                targetDimensionWidth = expandedDimensionWidth;
            } else {
                double compactWidth = fullWidth - snapSizeX(resources.prefWidth(-1)) - snapSpaceX(getHgap());
                double shortage = Math.max(0, compactWidth - availableWidth);
                targetDimensionWidth = Math.max(
                        dimension.getMinWidth(),
                        expandedDimensionWidth - Math.ceil(shortage));
            }
            if (dimension.getPrefWidth() != targetDimensionWidth) {
                dimension.setPrefWidth(targetDimensionWidth);
            }
        }
        super.layoutChildren();
    }

    private double measureFullWidth() {
        double fullWidth = snappedLeftInset() + snappedRightInset();
        for (Node control : getChildren()) {
            // Include the hidden button so widening the window restores it.
            fullWidth += snapSizeX(control.prefWidth(-1));
        }
        fullWidth += Math.max(0, getChildren().size() - 1) * snapSpaceX(getHgap());
        fullWidth += snapSizeX(expandedDimensionWidth) - snapSizeX(dimension.getPrefWidth());
        return fullWidth;
    }

    private double singleRowHeight(boolean includeResources) {
        double maxControlHeight = 0;
        for (Node control : getChildren()) {
            if (control == resources && !includeResources) {
                continue;
            }
            maxControlHeight = Math.max(maxControlHeight, snapSizeY(control.prefHeight(-1)));
        }
        return snappedTopInset() + maxControlHeight + snappedBottomInset();
    }
}
