package com.mcworldexplorer.ui;

import com.mcworldexplorer.preview.PreviewExporter;
import com.mcworldexplorer.preview.WorldDimension;
import com.mcworldexplorer.sdk.ExportGranularity;
import com.mcworldexplorer.sdk.ExportMaterialProfile;
import com.mcworldexplorer.sdk.ExportOriginMode;
import com.mcworldexplorer.sdk.ExportTextureMode;
import com.mcworldexplorer.sdk.McWorld;
import com.mcworldexplorer.sdk.SceneBuildRequest;
import com.mcworldexplorer.sdk.SceneExportFormat;
import com.mcworldexplorer.sdk.SceneExportOptions;
import com.mcworldexplorer.sdk.SceneExportProgress;
import com.mcworldexplorer.sdk.SceneExportResult;
import com.mcworldexplorer.sdk.SceneExporter;
import com.mcworldexplorer.sdk.WavefrontObjExporter;
import com.mcworldexplorer.sdk.WorldExplorerSdk;
import com.mcworldexplorer.storage.PortablePaths;
import com.mcworldexplorer.voxel.data.ChunkRectangle;
import com.mcworldexplorer.voxel.io.CancellationSignal;
import com.mcworldexplorer.voxel.resource.ModelRuleRegistry;
import com.mcworldexplorer.world.WorldInfo;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.concurrent.Task;
import javafx.event.ActionEvent;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.Separator;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.DirectoryChooser;
import javafx.stage.Modality;
import javafx.stage.Window;
import javafx.util.StringConverter;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * Non-blocking dialog for configuring and running asynchronous 3D scene exports.
 */
final class SceneExportDialog {
    static final List<String> WATER_BLOCK_IDS = List.of("minecraft:water", "minecraft:flowing_water");
    static final List<String> BEDROCK_BLOCK_IDS = List.of("minecraft:bedrock");
    static final List<String> INVISIBLE_BLOCK_IDS = List.of(
            "minecraft:barrier", "minecraft:light", "minecraft:structure_void");

    private static final int MAX_BASE_NAME_LENGTH = 128;

    private final Dialog<Void> dialog = new Dialog<>();
    private final VBox formBox = new VBox(10);
    private final ComboBox<SceneExportFormat> formatBox = new ComboBox<>();
    private final ComboBox<ExportGranularity> granularityBox = new ComboBox<>();
    private final Label granularityHint = new Label();
    private final Label fullBlockWarningBanner = new Label();
    private final ComboBox<ExportOriginMode> originBox = new ComboBox<>();
    private final ComboBox<ExportTextureMode> textureBox = new ComboBox<>();
    private final ComboBox<ExportMaterialProfile> materialProfileBox = new ComboBox<>();
    private final TextField emissiveStrengthField = new TextField("3.0");
    private final CheckBox capBoundariesCheck = new CheckBox("选区与裁剪盒边界封口（封闭六面切面）");
    private final CheckBox solidLeavesCheck = new CheckBox("树叶实心化（不透明暗底并剔除内部面）");
    private final CheckBox limitBlockBoxCheck = new CheckBox("精确三维方块裁剪范围（AABB）");
    private final TextField minXField = new TextField();
    private final TextField maxXField = new TextField();
    private final TextField minYField = new TextField("-64");
    private final TextField maxYField = new TextField("320");
    private final TextField minZField = new TextField();
    private final TextField maxZField = new TextField();
    private final CheckBox metadataSidecarCheck = new CheckBox("生成 .export.json 元数据清单");
    private final CheckBox excludeWaterCheck = new CheckBox("剔除水体");
    private final CheckBox excludeBedrockCheck = new CheckBox("剔除基岩");
    private final CheckBox excludeInvisibleCheck = new CheckBox("剔除隐形辅助方块");
    private final TextArea customExcludedArea = new TextArea();
    private final TextField outputDirField = new TextField();
    private final Button browseDirButton = new Button("浏览…");
    private final TextField baseNameField = new TextField();
    private final Label extensionLabel = new Label(".glb");
    private final ProgressBar progressBar = new ProgressBar(0);
    private final Label statusLabel = new Label();
    private final Button startButton;
    private final Button cancelButton;

    private final WorldInfo world;
    private final WorldDimension dimension;
    private final ChunkRectangle target;
    private final Path resourcePath;
    private final Path resourceInstance;
    private final ExportFolders exportFolders;
    private final Consumer<String> onExported;
    private final RulesPreparer rulesPreparer;
    private final Runnable onStateChanged;

    private ModelRuleRegistry modelRules;
    private ValidatedExportPlan validatedPlan;
    private AtomicBoolean activeCancelFlag;
    private long activeGeneration;
    private boolean preparingRules;
    private boolean exporting;
    private boolean updatingControls;
    private Path lastExportDirectory;

    @FunctionalInterface
    interface RulesPreparer {
        void prepare(Consumer<ModelRuleRegistry> onReady, Consumer<Exception> onFailure);
    }

    SceneExportDialog(
            Window owner,
            WorldInfo world,
            WorldDimension dimension,
            ChunkRectangle target,
            Path resourcePath,
            Path resourceInstance,
            ModelRuleRegistry modelRules,
            ExportFolders exportFolders,
            Consumer<String> onExported) {
        this(
                owner,
                world,
                dimension,
                target,
                resourcePath,
                resourceInstance,
                modelRules,
                exportFolders,
                onExported,
                (onReady, onFailure) -> onReady.accept(modelRules == null ? ModelRuleRegistry.defaults() : modelRules),
                () -> {});
    }

    SceneExportDialog(
            Window owner,
            WorldInfo world,
            WorldDimension dimension,
            ChunkRectangle target,
            Path resourcePath,
            Path resourceInstance,
            ModelRuleRegistry modelRules,
            ExportFolders exportFolders,
            Consumer<String> onExported,
            RulesPreparer rulesPreparer,
            Runnable onStateChanged) {
        this.world = Objects.requireNonNull(world, "world");
        this.dimension = Objects.requireNonNull(dimension, "dimension");
        this.target = Objects.requireNonNull(target, "target");
        this.resourcePath = resourcePath;
        this.resourceInstance = resourceInstance;
        this.modelRules = modelRules == null ? ModelRuleRegistry.defaults() : modelRules;
        this.exportFolders = Objects.requireNonNull(exportFolders, "exportFolders");
        this.onExported = Objects.requireNonNull(onExported, "onExported");
        this.rulesPreparer = Objects.requireNonNull(rulesPreparer, "rulesPreparer");
        this.onStateChanged = Objects.requireNonNull(onStateChanged, "onStateChanged");

        dialog.initOwner(owner);
        dialog.initModality(Modality.NONE);
        dialog.setResizable(true);
        dialog.setTitle("导出 3D 模型");
        dialog.setHeaderText(formatHeaderText(world.getLevelName(), dimension.displayName(), target));

        var pane = dialog.getDialogPane();
        var exportType = new ButtonType("开始导出", ButtonBar.ButtonData.OK_DONE);
        var openFolderType = new ButtonType("打开文件夹", ButtonBar.ButtonData.LEFT);
        pane.getButtonTypes().addAll(exportType, ButtonType.CANCEL, openFolderType);

        startButton = (Button) pane.lookupButton(exportType);
        cancelButton = (Button) pane.lookupButton(ButtonType.CANCEL);
        cancelButton.setText("取消");
        Button folderButton = (Button) pane.lookupButton(openFolderType);
        folderButton.setId("sceneExportFolder");
        folderButton.addEventFilter(ActionEvent.ACTION, event -> {
            event.consume();
            Path dir = currentFolderForOpen();
            exportFolders.show(pane.getScene().getWindow(), dir, world.getFolderPath());
        });

        configureControls();

        pane.setPrefWidth(560);
        VBox root = new VBox(10);
        progressBar.setMaxWidth(Double.MAX_VALUE);
        progressBar.setVisible(false);
        progressBar.managedProperty().bind(progressBar.visibleProperty());
        progressBar.visibleProperty().addListener((obs, before, after) -> resizeToContent());

        statusLabel.setWrapText(true);
        statusLabel.setMinWidth(0);
        statusLabel.setMaxWidth(Double.MAX_VALUE);
        statusLabel.setMinHeight(Region.USE_PREF_SIZE);
        statusLabel.setId("sceneExportStatus");
        statusLabel.textProperty().addListener((obs, before, after) -> resizeToContent());
        granularityHint.textProperty().addListener((obs, before, after) -> resizeToContent());
        granularityHint.visibleProperty().addListener((obs, before, after) -> resizeToContent());
        fullBlockWarningBanner.textProperty().addListener((obs, before, after) -> resizeToContent());
        fullBlockWarningBanner.visibleProperty().addListener((obs, before, after) -> resizeToContent());

        root.getChildren().addAll(formBox, progressBar, statusLabel);
        pane.setContent(root);

        validate();

        startButton.addEventFilter(ActionEvent.ACTION, event -> {
            event.consume();
            if (!exporting && !preparingRules && validatedPlan != null) {
                ValidatedExportPlan planToRun = validatedPlan;
                preparingRules = true;
                startButton.setDisable(true);
                rulesPreparer.prepare(
                        preparedRules -> {
                            preparingRules = false;
                            if (!dialog.isShowing() || exporting) {
                                startButton.setDisable(validatedPlan == null || exporting);
                                return;
                            }
                            updateModelRules(preparedRules);
                            startExport(planToRun);
                        },
                        failure -> {
                            preparingRules = false;
                            startButton.setDisable(validatedPlan == null || exporting);
                            statusLabel.setText("模型插件恢复失败：" + shortMessage(failure));
                            onStateChanged.run();
                        });
            }
        });
        cancelButton.addEventFilter(ActionEvent.ACTION, event -> {
            if (exporting) {
                event.consume();
                requestCancel();
            }
        });
        dialog.setOnCloseRequest(event -> {
            if (exporting) {
                requestCancel();
            }
        });
        dialog.setOnHidden(event -> {
            boolean changed = exporting || preparingRules;
            if (activeCancelFlag != null) {
                activeCancelFlag.set(true);
            }
            exporting = false;
            preparingRules = false;
            activeGeneration++;
            if (changed) {
                onStateChanged.run();
            }
        });
    }

    private void configureControls() {
        formatBox.setItems(FXCollections.observableArrayList(
                SceneExportFormat.GLB,
                SceneExportFormat.GLTF,
                SceneExportFormat.WAVEFRONT_OBJ));
        formatBox.setValue(SceneExportFormat.GLB);
        formatBox.setMaxWidth(Double.MAX_VALUE);
        formatBox.setConverter(new StringConverter<>() {
            @Override
            public String toString(SceneExportFormat value) {
                return value == null ? "" : value.displayName();
            }

            @Override
            public SceneExportFormat fromString(String string) {
                return null;
            }
        });

        granularityBox.setItems(FXCollections.observableArrayList(
                ExportGranularity.MERGED_SURFACE,
                ExportGranularity.PER_BLOCK_TYPE,
                ExportGranularity.PER_BLOCK_NODES,
                ExportGranularity.PER_BLOCK_INSTANCED));
        granularityBox.setValue(ExportGranularity.MERGED_SURFACE);
        granularityBox.setMaxWidth(Double.MAX_VALUE);
        granularityBox.setConverter(new StringConverter<>() {
            @Override
            public String toString(ExportGranularity value) {
                if (value == null) return "";
                return switch (value) {
                    case MERGED_SURFACE -> "合并表面（按区块分节点）";
                    case PER_BLOCK_TYPE -> "按方块类型拆分（同类合批）";
                    case PER_BLOCK_NODES -> "逐方块独立节点（全量实心 · Blender 拆件）";
                    case PER_BLOCK_INSTANCED -> "逐方块 GPU 实例化（引擎扩展）";
                };
            }

            @Override
            public ExportGranularity fromString(String string) {
                return null;
            }
        });

        granularityHint.getStyleClass().add("muted-text");
        granularityHint.setWrapText(true);
        granularityHint.setMinWidth(0);
        granularityHint.setMaxWidth(Double.MAX_VALUE);
        granularityHint.setMinHeight(Region.USE_PREF_SIZE);
        granularityHint.managedProperty().bind(granularityHint.visibleProperty());

        fullBlockWarningBanner.setId("sceneExportFullBlockWarning");
        fullBlockWarningBanner.getStyleClass().add("export-warning-banner");
        fullBlockWarningBanner.setWrapText(true);
        fullBlockWarningBanner.setMinWidth(0);
        fullBlockWarningBanner.setMaxWidth(Double.MAX_VALUE);
        fullBlockWarningBanner.setMinHeight(Region.USE_PREF_SIZE);
        fullBlockWarningBanner.setVisible(false);
        fullBlockWarningBanner.managedProperty().bind(fullBlockWarningBanner.visibleProperty());

        originBox.setItems(FXCollections.observableArrayList(
                ExportOriginMode.CENTERED,
                ExportOriginMode.ANCHOR,
                ExportOriginMode.WORLD));
        originBox.setValue(ExportOriginMode.CENTERED);
        originBox.setMaxWidth(Double.MAX_VALUE);
        originBox.setConverter(new StringConverter<>() {
            @Override
            public String toString(ExportOriginMode value) {
                if (value == null) return "";
                return switch (value) {
                    case CENTERED -> "居中且底部落地 (Y=0)";
                    case ANCHOR -> "选区西北角锚点";
                    case WORLD -> "保留 Minecraft 世界坐标";
                };
            }

            @Override
            public ExportOriginMode fromString(String string) {
                return null;
            }
        });

        textureBox.setItems(FXCollections.observableArrayList(
                ExportTextureMode.BAKED_ATLAS,
                ExportTextureMode.SEPARATE_TEXTURES));
        textureBox.setValue(ExportTextureMode.BAKED_ATLAS);
        textureBox.setMaxWidth(Double.MAX_VALUE);
        textureBox.setConverter(new StringConverter<>() {
            @Override
            public String toString(ExportTextureMode value) {
                if (value == null) return "";
                return switch (value) {
                    case BAKED_ATLAS -> "单张合并图集";
                    case SEPARATE_TEXTURES -> "独立贴图目录（支持 Mipmapping）";
                };
            }

            @Override
            public ExportTextureMode fromString(String string) {
                return null;
            }
        });

        materialProfileBox.setItems(FXCollections.observableArrayList(
                ExportMaterialProfile.STANDARD,
                ExportMaterialProfile.ENHANCED_PBR));
        materialProfileBox.setValue(ExportMaterialProfile.STANDARD);
        materialProfileBox.setMaxWidth(Double.MAX_VALUE);
        materialProfileBox.setConverter(new StringConverter<>() {
            @Override
            public String toString(ExportMaterialProfile value) {
                if (value == null) return "";
                return switch (value) {
                    case STANDARD -> "标准导出（传统兼容）";
                    case ENHANCED_PBR -> "增强 PBR 与静态自发光（推荐用于渲染）";
                };
            }

            @Override
            public ExportMaterialProfile fromString(String string) {
                return null;
            }
        });

        emissiveStrengthField.setPromptText("3.0");
        HBox.setHgrow(emissiveStrengthField, Priority.ALWAYS);
        Label strengthHint = new Label("0.0–100.0");
        strengthHint.getStyleClass().add("muted-text");
        HBox emissiveStrengthRow = new HBox(8, emissiveStrengthField, strengthHint);
        emissiveStrengthRow.setAlignment(Pos.CENTER_LEFT);

        metadataSidecarCheck.setSelected(true);

        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(8);
        GridPane.setHgrow(formatBox, Priority.ALWAYS);
        GridPane.setHgrow(granularityBox, Priority.ALWAYS);
        GridPane.setHgrow(originBox, Priority.ALWAYS);
        GridPane.setHgrow(textureBox, Priority.ALWAYS);
        GridPane.setHgrow(materialProfileBox, Priority.ALWAYS);
        GridPane.setHgrow(emissiveStrengthRow, Priority.ALWAYS);

        grid.addRow(0, new Label("导出格式"), formatBox);
        grid.addRow(1, new Label("导出粒度"), granularityBox);
        grid.addRow(2, new Label("坐标原点"), originBox);
        grid.addRow(3, new Label("贴图模式"), textureBox);
        grid.addRow(4, new Label("材质配置"), materialProfileBox);
        grid.addRow(5, new Label("自发光强度"), emissiveStrengthRow);

        minXField.setText(Long.toString((long) target.minX() * 16L));
        maxXField.setText(Long.toString((long) target.maxX() * 16L + 15L));
        minZField.setText(Long.toString((long) target.minZ() * 16L));
        maxZField.setText(Long.toString((long) target.maxZ() * 16L + 15L));

        for (TextField field : new TextField[]{minXField, maxXField, minYField, maxYField, minZField, maxZField}) {
            field.setPromptText("留空不限");
            HBox.setHgrow(field, Priority.ALWAYS);
        }
        HBox xRangeRow = new HBox(8, new Label("最小 X"), minXField, new Label("最大 X"), maxXField);
        xRangeRow.setAlignment(Pos.CENTER_LEFT);
        HBox yRangeRow = new HBox(8, new Label("最低 Y"), minYField, new Label("最高 Y"), maxYField);
        yRangeRow.setAlignment(Pos.CENTER_LEFT);
        HBox zRangeRow = new HBox(8, new Label("最小 Z"), minZField, new Label("最大 Z"), maxZField);
        zRangeRow.setAlignment(Pos.CENTER_LEFT);

        VBox geometryBox = new VBox(6,
                new Label("几何与元数据"),
                capBoundariesCheck,
                solidLeavesCheck,
                limitBlockBoxCheck,
                xRangeRow,
                yRangeRow,
                zRangeRow,
                metadataSidecarCheck);
        geometryBox.getChildren().getFirst().getStyleClass().add("section-caption");

        HBox quickFilterRow = new HBox(12, excludeWaterCheck, excludeBedrockCheck, excludeInvisibleCheck);
        quickFilterRow.setAlignment(Pos.CENTER_LEFT);

        customExcludedArea.setPromptText("自定义排除方块 ID（每行、空格或逗号分隔，例如 minecraft:grass_block）");
        customExcludedArea.setPrefRowCount(2);
        customExcludedArea.setWrapText(true);

        VBox filterBox = new VBox(6,
                new Label("方块过滤 / 剔除"),
                quickFilterRow,
                customExcludedArea);
        filterBox.getChildren().getFirst().getStyleClass().add("section-caption");

        outputDirField.setText(PortablePaths.exportsDirectory().toAbsolutePath().normalize().toString());
        HBox.setHgrow(outputDirField, Priority.ALWAYS);
        browseDirButton.setOnAction(event -> browseOutputDirectory());
        HBox dirRow = new HBox(8, outputDirField, browseDirButton);
        dirRow.setAlignment(Pos.CENTER_LEFT);

        baseNameField.setText(defaultBaseName(world.getLevelName(), target));
        HBox.setHgrow(baseNameField, Priority.ALWAYS);
        extensionLabel.getStyleClass().add("muted-text");
        HBox nameRow = new HBox(8, baseNameField, extensionLabel);
        nameRow.setAlignment(Pos.CENTER_LEFT);

        GridPane outputGrid = new GridPane();
        outputGrid.setHgap(10);
        outputGrid.setVgap(8);
        GridPane.setHgrow(dirRow, Priority.ALWAYS);
        GridPane.setHgrow(nameRow, Priority.ALWAYS);
        outputGrid.addRow(0, new Label("输出目录"), dirRow);
        outputGrid.addRow(1, new Label("文件名"), nameRow);

        formBox.getChildren().setAll(
                grid,
                granularityHint,
                fullBlockWarningBanner,
                new Separator(),
                geometryBox,
                new Separator(),
                filterBox,
                new Separator(),
                outputGrid);

        formatBox.valueProperty().addListener((obs, before, after) -> {
            syncFormatConstraints();
            validate();
        });
        granularityBox.valueProperty().addListener((obs, before, after) -> {
            syncFormatConstraints();
            validate();
        });
        originBox.valueProperty().addListener((obs, before, after) -> validate());
        textureBox.valueProperty().addListener((obs, before, after) -> validate());
        materialProfileBox.valueProperty().addListener((obs, before, after) -> {
            syncFormatConstraints();
            validate();
        });
        emissiveStrengthField.textProperty().addListener((obs, before, after) -> validate());
        capBoundariesCheck.selectedProperty().addListener((obs, before, after) -> validate());
        solidLeavesCheck.selectedProperty().addListener((obs, before, after) -> validate());
        limitBlockBoxCheck.selectedProperty().addListener((obs, before, after) -> {
            syncBlockBoxControls();
            validate();
        });
        minXField.textProperty().addListener((obs, before, after) -> validate());
        maxXField.textProperty().addListener((obs, before, after) -> validate());
        minYField.textProperty().addListener((obs, before, after) -> validate());
        maxYField.textProperty().addListener((obs, before, after) -> validate());
        minZField.textProperty().addListener((obs, before, after) -> validate());
        maxZField.textProperty().addListener((obs, before, after) -> validate());
        metadataSidecarCheck.selectedProperty().addListener((obs, before, after) -> validate());
        excludeWaterCheck.selectedProperty().addListener((obs, before, after) -> validate());
        excludeBedrockCheck.selectedProperty().addListener((obs, before, after) -> validate());
        excludeInvisibleCheck.selectedProperty().addListener((obs, before, after) -> validate());
        customExcludedArea.textProperty().addListener((obs, before, after) -> validate());
        outputDirField.textProperty().addListener((obs, before, after) -> validate());
        baseNameField.textProperty().addListener((obs, before, after) -> validate());

        syncFormatConstraints();
        syncBlockBoxControls();
    }

    private void syncFormatConstraints() {
        if (updatingControls) {
            return;
        }
        updatingControls = true;
        try {
            SceneExportFormat format = formatBox.getValue();
            boolean isObj = format == SceneExportFormat.WAVEFRONT_OBJ;
            if (isObj) {
                granularityBox.setValue(ExportGranularity.MERGED_SURFACE);
                textureBox.setValue(ExportTextureMode.BAKED_ATLAS);
                materialProfileBox.setValue(ExportMaterialProfile.STANDARD);
            }
            granularityBox.setDisable(isObj);
            textureBox.setDisable(isObj);
            materialProfileBox.setDisable(isObj);
            boolean enhancedPbr = !isObj && materialProfileBox.getValue() == ExportMaterialProfile.ENHANCED_PBR;
            emissiveStrengthField.setDisable(!enhancedPbr);
            String hint = describeGranularityHint(format, granularityBox.getValue());
            granularityHint.setText(hint);
            granularityHint.setVisible(!hint.isEmpty());
            String fullBlockWarning = describeFullBlockWarning(format, granularityBox.getValue());
            fullBlockWarningBanner.setText(fullBlockWarning);
            fullBlockWarningBanner.setVisible(!fullBlockWarning.isEmpty());
            extensionLabel.setText("." + (format == null ? SceneExportFormat.GLB : format).primaryExtension());
        } finally {
            updatingControls = false;
        }
    }

    private void syncBlockBoxControls() {
        boolean enabled = limitBlockBoxCheck.isSelected();
        minXField.setDisable(!enabled);
        maxXField.setDisable(!enabled);
        minYField.setDisable(!enabled);
        maxYField.setDisable(!enabled);
        minZField.setDisable(!enabled);
        maxZField.setDisable(!enabled);
    }

    private void browseOutputDirectory() {
        DirectoryChooser chooser = new DirectoryChooser();
        chooser.setTitle("选择 3D 资产导出目录");
        Path current = parsePathOrNull(outputDirField.getText());
        Path initial = existingDirectoryOrFallback(current, PortablePaths.exportsDirectory());
        if (initial != null) {
            chooser.setInitialDirectory(initial.toFile());
        }
        File selected = chooser.showDialog(dialog.getDialogPane().getScene().getWindow());
        if (selected != null) {
            outputDirField.setText(selected.toPath().toAbsolutePath().normalize().toString());
        }
    }

    private void validate() {
        if (exporting || updatingControls) {
            return;
        }
        validatedPlan = null;
        try {
            validatedPlan = validateAndBuildPlan(
                    world.getFolderPath(),
                    target,
                    outputDirField.getText(),
                    baseNameField.getText(),
                    formatBox.getValue(),
                    granularityBox.getValue(),
                    originBox.getValue(),
                    textureBox.getValue(),
                    materialProfileBox.getValue(),
                    emissiveStrengthField.getText(),
                    capBoundariesCheck.isSelected(),
                    solidLeavesCheck.isSelected(),
                    metadataSidecarCheck.isSelected(),
                    excludeWaterCheck.isSelected(),
                    excludeBedrockCheck.isSelected(),
                    excludeInvisibleCheck.isSelected(),
                    customExcludedArea.getText(),
                    limitBlockBoxCheck.isSelected(),
                    minXField.getText(),
                    maxXField.getText(),
                    minYField.getText(),
                    maxYField.getText(),
                    minZField.getText(),
                    maxZField.getText());
            String resourceSummary = resourcePath == null
                    ? "简化颜色模式"
                    : "资源包模式 (" + resourcePath.getFileName() + ")";
            statusLabel.setText(String.format(
                    "就绪 · 输出 %s.%s · %s",
                    validatedPlan.baseName(),
                    validatedPlan.format().primaryExtension(),
                    resourceSummary));
        } catch (IllegalArgumentException | UnsupportedOperationException | IOException error) {
            statusLabel.setText("参数无效：" + shortMessage(error));
        }
        startButton.setDisable(validatedPlan == null);
    }

    private void startExport(ValidatedExportPlan plan) {
        exporting = true;
        long generation = ++activeGeneration;
        AtomicBoolean cancelFlag = new AtomicBoolean(false);
        activeCancelFlag = cancelFlag;
        onStateChanged.run();

        formBox.setDisable(true);
        startButton.setDisable(true);
        cancelButton.setText("取消");
        cancelButton.setDisable(false);
        progressBar.setProgress(ProgressBar.INDETERMINATE_PROGRESS);
        progressBar.setVisible(true);
        statusLabel.setText("正在准备导出 3D 资产…");

        AtomicReference<ProgressUpdate> latestProgress = new AtomicReference<>();
        AtomicBoolean uiUpdatePending = new AtomicBoolean(false);
        SceneExportProgress progressCallback = (stage, completed, total, message) -> {
            if (cancelFlag.get()) {
                return;
            }
            latestProgress.set(new ProgressUpdate(stage, completed, total, message));
            if (uiUpdatePending.compareAndSet(false, true)) {
                Platform.runLater(() -> {
                    uiUpdatePending.set(false);
                    if (!dialog.isShowing() || generation != activeGeneration || !exporting || cancelFlag.get()) {
                        return;
                    }
                    ProgressUpdate update = latestProgress.get();
                    if (update != null) {
                        statusLabel.setText(update.message());
                        if (update.total() > 0) {
                            progressBar.setProgress(Math.clamp((double) update.completed() / update.total(), 0.0, 1.0));
                        } else {
                            progressBar.setProgress(ProgressBar.INDETERMINATE_PROGRESS);
                        }
                    }
                });
            }
        };

        CancellationSignal cancellation = cancelFlag::get;
        Path worldFolder = world.getFolderPath();
        String dimensionId = dimension.id();
        String mcVersion = world.getVersionName();
        ModelRuleRegistry rulesForRun = modelRules;
        Task<SceneExportResult> task = new Task<>() {
            @Override
            protected SceneExportResult call() throws Exception {
                return executeExport(
                        worldFolder,
                        dimensionId,
                        target,
                        resourcePath,
                        mcVersion,
                        resourceInstance,
                        rulesForRun,
                        plan,
                        cancellation,
                        progressCallback);
            }
        };

        task.setOnSucceeded(event -> {
            if (generation != activeGeneration) {
                return;
            }
            finishExportUi();
            SceneExportResult result = task.getValue();
            lastExportDirectory = result.primaryFile().getParent();
            cancelButton.setText("关闭");
            String summary = String.format(
                    "导出成功：%s\n顶点 %,d · 三角面 %,d · 材质 %d",
                    result.primaryFile(),
                    result.vertexCount(),
                    result.faceCount(),
                    result.materialCount());
            statusLabel.setText(summary);
            onExported.accept("已导出 3D 资产：" + result.primaryFile().getFileName());
        });

        task.setOnCancelled(event -> {
            if (generation != activeGeneration) {
                return;
            }
            finishExportUi();
            statusLabel.setText("已取消导出，未写入任何文件");
        });

        task.setOnFailed(event -> {
            if (generation != activeGeneration) {
                return;
            }
            finishExportUi();
            Throwable failure = task.getException();
            if (isCancellation(failure) || cancelFlag.get()) {
                statusLabel.setText("已取消导出，未写入任何文件");
            } else {
                statusLabel.setText("导出失败：" + shortMessage(failure));
            }
        });

        Thread worker = new Thread(task, "scene-3d-exporter");
        worker.setDaemon(true);
        worker.start();
    }

    private void requestCancel() {
        if (!exporting || activeCancelFlag == null) {
            return;
        }
        activeCancelFlag.set(true);
        cancelButton.setDisable(true);
        statusLabel.setText("正在取消导出并清理暂存…");
    }

    private void finishExportUi() {
        exporting = false;
        activeCancelFlag = null;
        formBox.setDisable(false);
        syncFormatConstraints();
        syncBlockBoxControls();
        progressBar.setVisible(false);
        progressBar.setProgress(0);
        cancelButton.setDisable(false);
        startButton.setDisable(validatedPlan == null);
        onStateChanged.run();
    }

    private Path currentFolderForOpen() {
        if (lastExportDirectory != null) {
            return lastExportDirectory;
        }
        Path parsed = parsePathOrNull(outputDirField.getText());
        return parsed != null ? parsed : PortablePaths.exportsDirectory();
    }

    private void resizeToContent() {
        if (!dialog.isShowing()) {
            return;
        }
        var pane = dialog.getDialogPane();
        pane.applyCss();
        pane.setPrefHeight(Region.USE_COMPUTED_SIZE);
        pane.setPrefHeight(Math.ceil(pane.prefHeight(pane.getWidth())));
        Window window = pane.getScene() == null ? null : pane.getScene().getWindow();
        if (window != null) {
            window.sizeToScene();
        }
    }

    void show() {
        dialog.show();
    }

    boolean isSameTarget(ChunkRectangle other) {
        return target.equals(other);
    }

    boolean isShowing() {
        return dialog.isShowing();
    }

    void updateModelRules(ModelRuleRegistry nextRules) {
        this.modelRules = nextRules == null ? ModelRuleRegistry.defaults() : nextRules;
    }

    boolean isExporting() {
        return exporting || preparingRules;
    }

    boolean matchesContext(
            ChunkRectangle otherTarget,
            Path otherResourcePath,
            Path otherResourceInstance,
            String otherRulesFingerprint) {
        return matchesDialogContext(
                target, resourcePath, resourceInstance, modelRules.fingerprint(),
                otherTarget, otherResourcePath, otherResourceInstance, otherRulesFingerprint);
    }

    static boolean matchesDialogContext(
            ChunkRectangle currentTarget,
            Path currentResourcePath,
            Path currentResourceInstance,
            String currentRulesFingerprint,
            ChunkRectangle otherTarget,
            Path otherResourcePath,
            Path otherResourceInstance,
            String otherRulesFingerprint) {
        return Objects.equals(currentTarget, otherTarget)
                && Objects.equals(currentResourcePath, otherResourcePath)
                && Objects.equals(currentResourceInstance, otherResourceInstance)
                && Objects.equals(currentRulesFingerprint, otherRulesFingerprint);
    }

    boolean focusIfOpen() {
        if (!dialog.isShowing()) {
            return false;
        }
        Window window = dialog.getDialogPane().getScene() == null
                ? null
                : dialog.getDialogPane().getScene().getWindow();
        if (window != null) {
            window.requestFocus();
        }
        return true;
    }

    void close() {
        boolean changed = exporting || preparingRules;
        if (activeCancelFlag != null) {
            activeCancelFlag.set(true);
        }
        exporting = false;
        preparingRules = false;
        activeGeneration++;
        dialog.setOnCloseRequest(null);
        dialog.close();
        if (changed) {
            onStateChanged.run();
        }
    }

    // ---- Pure validation and execution helpers (tested headlessly without JavaFX toolkit) ----

    record ValidatedExportPlan(
            Path outputDirectory,
            String baseName,
            SceneExportFormat format,
            SceneExportOptions options) {
    }

    static String formatHeaderText(String levelName, String dimensionDisplayName, ChunkRectangle target) {
        Objects.requireNonNull(target, "target");
        long minBlockX = (long) target.minX() * 16L;
        long maxBlockX = (long) target.maxX() * 16L + 15L;
        long minBlockZ = (long) target.minZ() * 16L;
        long maxBlockZ = (long) target.maxZ() * 16L + 15L;
        return String.format(
                "%s · %s · %d × %d 区块（区块 X %d..%d, Z %d..%d｜方块 X %d..%d, Z %d..%d）",
                levelName,
                dimensionDisplayName,
                target.width(),
                target.depth(),
                target.minX(),
                target.maxX(),
                target.minZ(),
                target.maxZ(),
                minBlockX,
                maxBlockX,
                minBlockZ,
                maxBlockZ);
    }

    static String defaultBaseName(String worldName, ChunkRectangle target) {
        Objects.requireNonNull(target, "target");
        String cleaned = worldName == null ? "" : worldName.replaceAll("[^A-Za-z0-9._-]", "_");
        while (cleaned.contains("..")) {
            cleaned = cleaned.replace("..", "_");
        }
        cleaned = cleaned.replaceAll("_+", "_").replaceAll("^[._]+|[._]+$", "");
        if (cleaned.isEmpty() || ".".equals(cleaned) || "..".equals(cleaned)) {
            cleaned = "mcwe_scene";
        }
        String suffix = "_" + target.minX() + "_" + target.minZ();
        int maxPrefixLen = MAX_BASE_NAME_LENGTH - suffix.length();
        if (maxPrefixLen <= 0) {
            return WavefrontObjExporter.validateBaseName("mcwe_scene" + suffix);
        }
        if (cleaned.length() > maxPrefixLen) {
            cleaned = cleaned.substring(0, maxPrefixLen).replaceAll("[._]+$", "");
            if (cleaned.isEmpty()) {
                cleaned = "mcwe_scene";
                if (cleaned.length() > maxPrefixLen) {
                    cleaned = cleaned.substring(0, maxPrefixLen);
                }
            }
        }
        return WavefrontObjExporter.validateBaseName(cleaned + suffix);
    }

    static ExportGranularity effectiveGranularity(SceneExportFormat format, ExportGranularity selected) {
        Objects.requireNonNull(format, "format");
        ExportGranularity fallback = selected == null ? ExportGranularity.MERGED_SURFACE : selected;
        return format == SceneExportFormat.WAVEFRONT_OBJ ? ExportGranularity.MERGED_SURFACE : fallback;
    }

    static ExportTextureMode effectiveTextureMode(SceneExportFormat format, ExportTextureMode selected) {
        Objects.requireNonNull(format, "format");
        ExportTextureMode fallback = selected == null ? ExportTextureMode.BAKED_ATLAS : selected;
        return format == SceneExportFormat.WAVEFRONT_OBJ ? ExportTextureMode.BAKED_ATLAS : fallback;
    }

    static ExportMaterialProfile effectiveMaterialProfile(SceneExportFormat format, ExportMaterialProfile selected) {
        Objects.requireNonNull(format, "format");
        ExportMaterialProfile fallback = selected == null ? ExportMaterialProfile.STANDARD : selected;
        return format == SceneExportFormat.WAVEFRONT_OBJ ? ExportMaterialProfile.STANDARD : fallback;
    }

    static List<String> parseCustomExcludedBlockIds(String rawInput) {
        if (rawInput == null || rawInput.isBlank()) {
            return List.of();
        }
        Set<String> ids = new LinkedHashSet<>();
        for (String token : rawInput.trim().split("[\\s,，]+")) {
            if (!token.isEmpty()) {
                ids.add(token);
            }
        }
        return List.copyOf(ids);
    }

    static String describeGranularityHint(SceneExportFormat format, ExportGranularity granularity) {
        if (format == SceneExportFormat.WAVEFRONT_OBJ) {
            return "OBJ 仅支持合并表面、单张图集与标准材质";
        }
        ExportGranularity resolved = granularity == null ? ExportGranularity.MERGED_SURFACE : granularity;
        return switch (resolved) {
            case MERGED_SURFACE -> "按区块合并可见表面并保留邻域剔除，面数最少且内存占用最低。";
            case PER_BLOCK_TYPE -> "按方块种类分节点合批导出，兼顾低面数与按材质/种类批量编辑。";
            case PER_BLOCK_NODES -> "包含被遮挡内部方块与完整 6 面几何，便于在 Blender 中直接拆件框选；建议启用精确三维方块裁剪（AABB）避开无关地形与地下岩层，单次上限 100,000 非空气方块。";
            case PER_BLOCK_INSTANCED -> "使用 EXT_mesh_gpu_instancing 实例化扩展导出全量方块，面向引擎批量渲染，单次上限 250,000 非空气方块。";
        };
    }

    static String describeFullBlockWarning(SceneExportFormat format, ExportGranularity granularity) {
        if (format == SceneExportFormat.WAVEFRONT_OBJ || granularity == null) {
            return "";
        }
        return switch (granularity) {
            case PER_BLOCK_NODES -> "提醒：逐方块独立节点会导出包含地下岩层与墙体内部在内的全部非空气方块（上限 100,000 块）。建议勾选下方「精确三维方块裁剪范围（AABB）」并将最低 Y 抬高至地表附近，避开用不到的地下方块。";
            case PER_BLOCK_INSTANCED -> "提醒：逐方块 GPU 实例化会导出包含地下岩层与墙体内部在内的全部非空气方块（上限 250,000 块），且仅面向支持 EXT_mesh_gpu_instancing 的引擎。建议勾选下方「精确三维方块裁剪范围（AABB）」并将最低 Y 抬高至地表附近。";
            case MERGED_SURFACE, PER_BLOCK_TYPE -> "";
        };
    }

    static SceneExportOptions buildValidatedOptions(
            SceneExportFormat format,
            ExportGranularity granularity,
            ExportOriginMode originMode,
            ExportTextureMode textureMode,
            boolean capSelectionBoundaries,
            boolean solidLeaves,
            boolean writeMetadataSidecar,
            boolean excludeWater,
            boolean excludeBedrock,
            boolean excludeInvisible,
            String customExcludedText) {
        return buildValidatedOptions(
                format,
                granularity,
                originMode,
                textureMode,
                capSelectionBoundaries,
                solidLeaves,
                writeMetadataSidecar,
                excludeWater,
                excludeBedrock,
                excludeInvisible,
                customExcludedText,
                false,
                null,
                null);
    }

    static SceneExportOptions buildValidatedOptions(
            SceneExportFormat format,
            ExportGranularity granularity,
            ExportOriginMode originMode,
            ExportTextureMode textureMode,
            boolean capSelectionBoundaries,
            boolean solidLeaves,
            boolean writeMetadataSidecar,
            boolean excludeWater,
            boolean excludeBedrock,
            boolean excludeInvisible,
            String customExcludedText,
            boolean limitYRange,
            String minYText,
            String maxYText) {
        return buildValidatedOptions(
                format,
                granularity,
                originMode,
                textureMode,
                ExportMaterialProfile.STANDARD,
                null,
                capSelectionBoundaries,
                solidLeaves,
                writeMetadataSidecar,
                excludeWater,
                excludeBedrock,
                excludeInvisible,
                customExcludedText,
                limitYRange,
                null,
                null,
                minYText,
                maxYText,
                null,
                null);
    }

    static SceneExportOptions buildValidatedOptions(
            SceneExportFormat format,
            ExportGranularity granularity,
            ExportOriginMode originMode,
            ExportTextureMode textureMode,
            ExportMaterialProfile materialProfile,
            String emissiveStrengthText,
            boolean capSelectionBoundaries,
            boolean solidLeaves,
            boolean writeMetadataSidecar,
            boolean excludeWater,
            boolean excludeBedrock,
            boolean excludeInvisible,
            String customExcludedText,
            boolean limitBlockBox,
            String minXText,
            String maxXText,
            String minYText,
            String maxYText,
            String minZText,
            String maxZText) {
        Objects.requireNonNull(format, "format");
        ExportGranularity resolvedGranularity = effectiveGranularity(format, granularity);
        ExportTextureMode resolvedTextureMode = effectiveTextureMode(format, textureMode);
        ExportMaterialProfile resolvedMaterialProfile = effectiveMaterialProfile(format, materialProfile);
        ExportOriginMode resolvedOrigin = originMode == null ? ExportOriginMode.CENTERED : originMode;

        double resolvedEmissiveStrength = SceneExportOptions.DEFAULT_EMISSIVE_STRENGTH;
        if (resolvedMaterialProfile == ExportMaterialProfile.ENHANCED_PBR) {
            String trimmedStrength = emissiveStrengthText == null ? "" : emissiveStrengthText.trim();
            if (trimmedStrength.isEmpty()) {
                throw new IllegalArgumentException("增强 PBR 模式下自发光强度不能为空");
            }
            try {
                resolvedEmissiveStrength = Double.parseDouble(trimmedStrength);
            } catch (NumberFormatException ex) {
                throw new IllegalArgumentException("自发光强度必须为有效数字");
            }
            if (!Double.isFinite(resolvedEmissiveStrength)
                    || resolvedEmissiveStrength < 0.0
                    || resolvedEmissiveStrength > SceneExportOptions.MAX_EMISSIVE_STRENGTH) {
                throw new IllegalArgumentException(
                        "自发光强度必须在 0.0 到 " + SceneExportOptions.MAX_EMISSIVE_STRENGTH + " 之间");
            }
        }

        List<String> excluded = new ArrayList<>();
        if (excludeWater) {
            excluded.addAll(WATER_BLOCK_IDS);
        }
        if (excludeBedrock) {
            excluded.addAll(BEDROCK_BLOCK_IDS);
        }
        if (excludeInvisible) {
            excluded.addAll(INVISIBLE_BLOCK_IDS);
        }
        excluded.addAll(parseCustomExcludedBlockIds(customExcludedText));

        SceneExportOptions.Builder builder = SceneExportOptions.builder()
                .originMode(resolvedOrigin)
                .granularity(resolvedGranularity)
                .textureMode(resolvedTextureMode)
                .materialProfile(resolvedMaterialProfile)
                .emissiveStrength(resolvedEmissiveStrength)
                .capSelectionBoundaries(capSelectionBoundaries)
                .solidLeaves(solidLeaves)
                .excludedBlockIds(excluded)
                .writeMetadataSidecar(writeMetadataSidecar);

        if (limitBlockBox) {
            Long minX = parseOptionalLong(minXText, "最小 X");
            Long maxX = parseOptionalLong(maxXText, "最大 X");
            Integer minY = parseOptionalInt(minYText, "最低 Y");
            Integer maxY = parseOptionalInt(maxYText, "最高 Y");
            Long minZ = parseOptionalLong(minZText, "最小 Z");
            Long maxZ = parseOptionalLong(maxZText, "最大 Z");
            if (minX == null && maxX == null && minY == null && maxY == null && minZ == null && maxZ == null) {
                throw new IllegalArgumentException("启用精确三维方块裁剪时，至少填写一个坐标边界");
            }
            if (minX != null && maxX != null && minX > maxX) {
                throw new IllegalArgumentException("最小 X 不能大于最大 X");
            }
            if (minY != null && maxY != null && minY > maxY) {
                throw new IllegalArgumentException("最低 Y 不能大于最高 Y");
            }
            if (minZ != null && maxZ != null && minZ > maxZ) {
                throw new IllegalArgumentException("最小 Z 不能大于最大 Z");
            }
            if (minX != null) builder.minX(minX);
            if (maxX != null) builder.maxX(maxX);
            if (minY != null) builder.minY(minY);
            if (maxY != null) builder.maxY(maxY);
            if (minZ != null) builder.minZ(minZ);
            if (maxZ != null) builder.maxZ(maxZ);
        }

        SceneExportOptions options = builder.build();
        SceneExporter.forFormat(format).validateOptions(options);
        return options;
    }

    private static Long parseOptionalLong(String text, String label) {
        String trimmed = text == null ? "" : text.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        try {
            return Long.parseLong(trimmed);
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(label + " 必须为有效整数");
        }
    }

    private static Integer parseOptionalInt(String text, String label) {
        String trimmed = text == null ? "" : text.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        try {
            return Integer.parseInt(trimmed);
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(label + " 必须为有效整数");
        }
    }

    static ValidatedExportPlan validateAndBuildPlan(
            Path worldFolder,
            String outputDirText,
            String baseNameText,
            SceneExportFormat format,
            ExportGranularity granularity,
            ExportOriginMode originMode,
            ExportTextureMode textureMode,
            boolean capSelectionBoundaries,
            boolean solidLeaves,
            boolean writeMetadataSidecar,
            boolean excludeWater,
            boolean excludeBedrock,
            boolean excludeInvisible,
            String customExcludedText) throws IOException {
        return validateAndBuildPlan(
                worldFolder,
                outputDirText,
                baseNameText,
                format,
                granularity,
                originMode,
                textureMode,
                capSelectionBoundaries,
                solidLeaves,
                writeMetadataSidecar,
                excludeWater,
                excludeBedrock,
                excludeInvisible,
                customExcludedText,
                false,
                null,
                null);
    }

    static ValidatedExportPlan validateAndBuildPlan(
            Path worldFolder,
            String outputDirText,
            String baseNameText,
            SceneExportFormat format,
            ExportGranularity granularity,
            ExportOriginMode originMode,
            ExportTextureMode textureMode,
            boolean capSelectionBoundaries,
            boolean solidLeaves,
            boolean writeMetadataSidecar,
            boolean excludeWater,
            boolean excludeBedrock,
            boolean excludeInvisible,
            String customExcludedText,
            boolean limitYRange,
            String minYText,
            String maxYText) throws IOException {
        return validateAndBuildPlan(
                worldFolder,
                null,
                outputDirText,
                baseNameText,
                format,
                granularity,
                originMode,
                textureMode,
                ExportMaterialProfile.STANDARD,
                null,
                capSelectionBoundaries,
                solidLeaves,
                writeMetadataSidecar,
                excludeWater,
                excludeBedrock,
                excludeInvisible,
                customExcludedText,
                limitYRange,
                null,
                null,
                minYText,
                maxYText,
                null,
                null);
    }

    static ValidatedExportPlan validateAndBuildPlan(
            Path worldFolder,
            ChunkRectangle target,
            String outputDirText,
            String baseNameText,
            SceneExportFormat format,
            ExportGranularity granularity,
            ExportOriginMode originMode,
            ExportTextureMode textureMode,
            ExportMaterialProfile materialProfile,
            String emissiveStrengthText,
            boolean capSelectionBoundaries,
            boolean solidLeaves,
            boolean writeMetadataSidecar,
            boolean excludeWater,
            boolean excludeBedrock,
            boolean excludeInvisible,
            String customExcludedText,
            boolean limitBlockBox,
            String minXText,
            String maxXText,
            String minYText,
            String maxYText,
            String minZText,
            String maxZText) throws IOException {
        Objects.requireNonNull(worldFolder, "worldFolder");
        if (outputDirText == null || outputDirText.isBlank()) {
            throw new IllegalArgumentException("输出目录不能为空");
        }
        Path outputDir = Path.of(outputDirText.trim()).toAbsolutePath().normalize();
        PreviewExporter.requireOutsideWorld(outputDir, worldFolder);

        String validBaseName = WavefrontObjExporter.validateBaseName(baseNameText);
        SceneExportFormat resolvedFormat = format == null ? SceneExportFormat.GLB : format;
        SceneExportOptions options = buildValidatedOptions(
                resolvedFormat,
                granularity,
                originMode,
                textureMode,
                materialProfile,
                emissiveStrengthText,
                capSelectionBoundaries,
                solidLeaves,
                writeMetadataSidecar,
                excludeWater,
                excludeBedrock,
                excludeInvisible,
                customExcludedText,
                limitBlockBox,
                minXText,
                maxXText,
                minYText,
                maxYText,
                minZText,
                maxZText);
        if (target != null && limitBlockBox && !options.toMeshBuildOptions().intersectsChunkRange(target)) {
            throw new IllegalArgumentException(String.format(
                    "精确裁剪 X/Z 范围与当前区块选区无交集（选区方块范围为 X %d..%d, Z %d..%d）",
                    (long) target.minX() * 16L,
                    (long) target.maxX() * 16L + 15L,
                    (long) target.minZ() * 16L,
                    (long) target.maxZ() * 16L + 15L));
        }
        return new ValidatedExportPlan(outputDir, validBaseName, resolvedFormat, options);
    }

    static SceneExportResult executeExport(
            Path worldFolder,
            String dimensionId,
            ChunkRectangle target,
            Path resourcePath,
            String minecraftVersion,
            Path resourceInstance,
            ModelRuleRegistry modelRules,
            ValidatedExportPlan plan,
            CancellationSignal cancellation,
            SceneExportProgress progress) throws IOException {
        Objects.requireNonNull(worldFolder, "worldFolder");
        Objects.requireNonNull(dimensionId, "dimensionId");
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(plan, "plan");
        CancellationSignal effectiveCancel = cancellation == null ? CancellationSignal.NONE : cancellation;
        SceneExportProgress effectiveProgress = progress == null ? SceneExportProgress.NONE : progress;

        PreviewExporter.requireOutsideWorld(plan.outputDirectory(), worldFolder);

        SceneBuildRequest.Builder builder = SceneBuildRequest.builder(target)
                .dimensionId(dimensionId)
                .modelRules(modelRules == null ? ModelRuleRegistry.defaults() : modelRules)
                .cancellation(effectiveCancel);
        if (resourcePath != null && minecraftVersion != null && !minecraftVersion.isBlank()) {
            builder.clientJar(resourcePath, minecraftVersion);
            if (resourceInstance != null) {
                builder.instanceDirectory(resourceInstance);
            }
        }
        SceneBuildRequest buildRequest = builder.build();
        McWorld mcWorld = WorldExplorerSdk.openWorld(worldFolder);
        return mcWorld.exportScene(
                buildRequest,
                plan.outputDirectory(),
                plan.baseName(),
                SceneExporter.forFormat(plan.format()),
                plan.options(),
                effectiveProgress);
    }

    private static boolean isCancellation(Throwable failure) {
        Throwable cursor = failure;
        while (cursor != null) {
            if (cursor instanceof CancellationException) {
                return true;
            }
            cursor = cursor.getCause();
        }
        return false;
    }

    private static Path parsePathOrNull(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return Path.of(text.trim()).toAbsolutePath().normalize();
        } catch (RuntimeException invalid) {
            return null;
        }
    }

    private static Path existingDirectoryOrFallback(Path candidate, Path fallback) {
        for (Path path : new Path[]{candidate, fallback}) {
            Path cursor = path;
            while (cursor != null) {
                if (Files.isDirectory(cursor)) {
                    return cursor;
                }
                cursor = cursor.getParent();
            }
        }
        return null;
    }

    private static String shortMessage(Throwable failure) {
        Throwable cause = failure;
        while (cause != null && cause.getCause() != null) {
            cause = cause.getCause();
        }
        if (cause == null) {
            return "未知错误";
        }
        String message = cause.getMessage();
        return message == null || message.isBlank()
                ? cause.getClass().getSimpleName().toLowerCase(Locale.ROOT)
                : message;
    }

    private record ProgressUpdate(SceneExportProgress.Stage stage, int completed, int total, String message) {
    }
}
