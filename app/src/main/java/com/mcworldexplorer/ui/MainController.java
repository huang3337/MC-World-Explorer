package com.mcworldexplorer.ui;

import com.mcworldexplorer.nbt.LevelDatReader;
import com.mcworldexplorer.preview.DimensionHeightRange;
import com.mcworldexplorer.preview.PreviewGenerationResult;
import com.mcworldexplorer.preview.PreviewLayer;
import com.mcworldexplorer.preview.PreviewRequest;
import com.mcworldexplorer.preview.WorldDimension;
import com.mcworldexplorer.storage.LegacyDataImporter;
import com.mcworldexplorer.storage.PortableSettings;
import com.mcworldexplorer.update.AllowedExternalUrls;
import com.mcworldexplorer.update.AppVersion;
import com.mcworldexplorer.update.UpdateCheckClient;
import com.mcworldexplorer.world.WorldInfo;
import com.mcworldexplorer.world.WorldScanner;
import javafx.animation.FadeTransition;
import javafx.animation.Interpolator;
import javafx.application.Platform;
import javafx.concurrent.Task;
import javafx.event.ActionEvent;
import javafx.event.Event;
import javafx.fxml.FXML;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.control.RadioMenuItem;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.SplitPane;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.control.TreeItem;
import javafx.scene.control.TreeView;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.util.Duration;
import javafx.stage.DirectoryChooser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.SimpleDateFormat;
import java.text.Collator;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

public class MainController {
    private static final Logger LOGGER = LoggerFactory.getLogger(MainController.class);
    private static final String UNKNOWN = "未知";
    private static final String NOT_AVAILABLE = "-";
    private static final String NO_SELECTION = "选择一个世界";
    private static final String PARSE_FAILED = "解析失败";
    private static final String CHOOSE_FOLDER_TITLE = "选择 Minecraft 目录";
    private static final String SCANNING = "正在查找世界…";
    private static final String NO_WORLDS = "未找到可识别的世界，请选择其他目录";
    private static final String FOLDER_NOT_FOUND = "目录不存在，请选择 Minecraft 目录";
    private static final SimpleDateFormat DATE_FORMAT = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss");

    private final PortableSettings portableSettings = new PortableSettings();
    private final UpdateCheckClient updateCheckClient = new UpdateCheckClient();
    private Path selectedRootPath;
    private String pendingScanWarning;
    private String libraryNotice = "";
    private Map<String, List<WorldInfo>> library = Map.of();
    private Path openWorldPath;
    private boolean updatingTree;
    private Task<WorldScanner.ScanResult> activeScan;
    private double sidebarPosition = 0.23;
    private Consumer<String> documentOpener = address -> { throw new IllegalStateException("浏览器服务尚未初始化"); };
    private volatile UpdateCheckClient.CheckResult latestUpdateResult;

    public void setDocumentOpener(Consumer<String> opener) {
        documentOpener = Objects.requireNonNull(opener);
    }

    private void openAllowedExternalUrl(String url) {
        documentOpener.accept(AllowedExternalUrls.requireAllowed(url));
    }

    @FXML
    private void handleSettings() {
        var owner = (javafx.stage.Stage) workspaceSplitPane.getScene().getWindow();
        try {
            SettingsDialog.show(owner, portableSettings, mapViewerController, selectedRootPath, activeScan != null,
                    this::useLibraryRoot, this::refreshAfterLegacyImport);
        } catch (IOException failure) {
            var alert = new javafx.scene.control.Alert(javafx.scene.control.Alert.AlertType.ERROR,
                    "无法读取设置：" + failure.getMessage());
            alert.initOwner(owner);
            alert.showAndWait();
        }
    }

    @FXML
    private void handleAbout() {
        showAboutModal();
    }

    private void showAboutModal() {
        VBox[] holder = new VBox[1];
        VBox card = AboutDialog.createAboutCard(
                this::openAllowedExternalUrl,
                this::ignoreUpdateVersion,
                this::runManualUpdateCheck,
                (repoLabel, targetUrl) -> showRepoConfirmModal(repoLabel, targetUrl, () -> showModalCard(holder[0])),
                this::closeModalOverlay);
        holder[0] = card;
        showModalCard(card);
    }

    private void showRepoConfirmModal(String repoLabel, String targetUrl, Runnable onBack) {
        VBox confirmCard = AboutDialog.createRepoConfirmCard(
                repoLabel,
                targetUrl,
                onBack,
                url -> {
                    openAllowedExternalUrl(url);
                    closeModalOverlay();
                });
        showModalCard(confirmCard);
    }

    private void showFirstRunImportModal(Runnable onFinished) {
        var scene = appRoot == null ? null : appRoot.getScene();
        var owner = scene == null ? null : scene.getWindow();
        VBox importCard = AboutDialog.createFirstRunImportCard(
                owner,
                result -> {
                    refreshAfterLegacyImport();
                    closeModalOverlay();
                    if (onFinished != null) {
                        onFinished.run();
                    }
                },
                () -> {
                    try {
                        portableSettings.markFirstRunCompleted();
                    } catch (IOException e) {
                        LOGGER.warn("Failed to persist first-run completion state", e);
                    }
                    closeModalOverlay();
                    if (onFinished != null) {
                        onFinished.run();
                    }
                });
        showModalCard(importCard);
    }

    private void showModalCard(Node card) {
        if (modalOverlay == null) return;
        modalOverlay.getChildren().setAll(card);
        modalOverlay.setManaged(true);
        modalOverlay.setVisible(true);
        Platform.runLater(() -> {
            Node primary = card.lookup("#aboutCheckUpdateButton");
            if (primary == null) primary = card.lookup("#repoConfirmOpenButton");
            if (primary == null) primary = card.lookup("#firstRunChooseImportButton");
            if (primary != null) {
                primary.requestFocus();
            } else {
                card.requestFocus();
            }
        });
    }

    private void closeModalOverlay() {
        if (modalOverlay == null) return;
        modalOverlay.getChildren().clear();
        modalOverlay.setVisible(false);
        modalOverlay.setManaged(false);
        if (workspaceSplitPane != null) {
            Platform.runLater(workspaceSplitPane::requestFocus);
        }
    }

    private UpdateCheckClient.CheckResult runManualUpdateCheck() {
        AppVersion current = AppVersion.currentVersion().orElse(null);
        if (current == null) {
            return UpdateCheckClient.CheckResult.failed("无法解析当前版本信息，请直接前往仓库查看。");
        }
        UpdateCheckClient.CheckResult result = updateCheckClient.checkForUpdate(current);
        latestUpdateResult = result;
        try {
            portableSettings.saveLastUpdateCheckEpochMs(System.currentTimeMillis());
        } catch (IOException e) {
            LOGGER.debug("Failed to record last update check timestamp", e);
        }
        Platform.runLater(this::refreshUpdateBadge);
        return result;
    }

    private void ignoreUpdateVersion(String normalizedVersion) {
        try {
            portableSettings.saveIgnoredUpdateVersion(normalizedVersion);
        } catch (IOException e) {
            LOGGER.warn("Failed to save ignored update version", e);
        }
        refreshUpdateBadge();
    }

    private void refreshUpdateBadge() {
        if (aboutUpdateBadge == null) return;
        boolean show = false;
        UpdateCheckClient.CheckResult result = latestUpdateResult;
        if (result != null
                && result.status() == UpdateCheckClient.Status.UPDATE_AVAILABLE
                && result.release() != null) {
            String ignored = "";
            try {
                ignored = portableSettings.loadIgnoredUpdateVersion();
            } catch (IOException ignoredError) {
                // Keep showing badge if settings cannot be read.
            }
            show = !result.release().version().normalized().equals(ignored);
        }
        aboutUpdateBadge.setManaged(show);
        aboutUpdateBadge.setVisible(show);
    }

    private void startSilentUpdateCheckIfDue() {
        AppVersion current = AppVersion.currentVersion().orElse(null);
        if (current == null) return;
        Thread checker = new Thread(() -> {
            try {
                if (!portableSettings.isCheckUpdatesOnStartup()) {
                    return;
                }
                long now = System.currentTimeMillis();
                long last = portableSettings.loadLastUpdateCheckEpochMs();
                if (last > 0 && now - last < PortableSettings.UPDATE_CHECK_COOLDOWN_MS) {
                    return;
                }
                UpdateCheckClient.CheckResult result = updateCheckClient.checkForUpdate(current);
                portableSettings.saveLastUpdateCheckEpochMs(now);
                if (result.status() == UpdateCheckClient.Status.UPDATE_AVAILABLE && result.release() != null) {
                    latestUpdateResult = result;
                    Platform.runLater(this::refreshUpdateBadge);
                }
            } catch (IOException | RuntimeException ignored) {
                // Startup update checks are strictly silent on offline/error conditions.
            }
        }, "startup-update-check");
        checker.setDaemon(true);
        checker.start();
    }

    private void refreshAfterLegacyImport() {
        try {
            portableSettings.markFirstRunCompleted();
        } catch (IOException e) {
            LOGGER.warn("Failed to mark first run completed after import", e);
        }
        try {
            var prefs = portableSettings.loadRuntimePreferences();
            boolean dark = portableSettings.usesDarkTheme();
            var profile = portableSettings.loadViewerPerformanceProfile()
                    .map(com.mcworldexplorer.viewer.ViewerPerformanceProfile::fromSetting)
                    .orElseGet(() -> mapViewerController != null
                            ? mapViewerController.currentProfile()
                            : com.mcworldexplorer.viewer.ViewerPerformanceProfile.BASIC);
            if (mapViewerController != null) {
                mapViewerController.reloadAfterLegacyImport(prefs.scanWorkers(), dark, profile);
            }
        } catch (IOException e) {
            LOGGER.warn("Failed to reload appearance and preferences after legacy import", e);
        }
        try {
            Path importedRoot = portableSettings.loadCustomSavesPath()
                    .orElseGet(WorldScanner::getDefaultGameRoot);
            if (importedRoot != null && Files.exists(importedRoot)) {
                useLibraryRoot(importedRoot);
            }
        } catch (IOException e) {
            LOGGER.warn("Failed to reload saves root after legacy import", e);
        }
    }

    @FXML
    private StackPane appRoot;
    @FXML
    private StackPane modalOverlay;
    @FXML
    private Button aboutButton;
    @FXML
    private Region aboutUpdateBadge;
    @FXML
    private SplitPane workspaceSplitPane;
    @FXML
    private VBox worldSidebar;
    @FXML
    private ToggleButton detailsToggleButton;
    @FXML
    private ScrollPane detailsPane;
    private final FadeTransition detailsFade = new FadeTransition();
    @FXML
    private Label folderPathLabel;
    @FXML
    private Button copyPathButton;
    @FXML
    private Label worldSummaryLabel;

    @FXML
    private TreeView<WorldTreeNode> worldTreeView;
    @FXML
    private Button chooseFolderButton;
    @FXML
    private Button refreshLibraryButton;
    @FXML
    private TextField worldSearch;
    @FXML
    private RadioMenuItem sortByName;
    @FXML
    private ProgressIndicator scanProgressIndicator;
    @FXML
    private Label scanStatusLabel;
    @FXML
    private Label worldNameLabel;
    @FXML
    private Label versionLabel;
    @FXML
    private Label gameModeLabel;
    @FXML
    private Label folderCreationTimeLabel;
    @FXML
    private Label lastPlayedLabel;
    @FXML
    private Label gameTimeLabel;
    @FXML
    private Label seedLabel;
    @FXML
    private Label spawnPosLabel;
    @FXML
    private Label playerPosLabel;
    @FXML
    private MapViewerController mapViewerController;

    public void shutdown() {
        detailsFade.stop();
        if (activeScan != null) {
            activeScan.cancel();
            activeScan = null;
        }
        closeModalOverlay();
        if (mapViewerController != null) {
            mapViewerController.shutdown();
        }
    }

    @FXML
    public void initialize() {
        if (modalOverlay != null) {
            modalOverlay.setOnMouseClicked(Event::consume);
            modalOverlay.setOnMousePressed(Event::consume);
            modalOverlay.setOnMouseReleased(Event::consume);
            modalOverlay.setOnScroll(Event::consume);
            modalOverlay.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
                if (event.getCode() == KeyCode.ESCAPE && !modalOverlay.getChildren().isEmpty()) {
                    Node activeCard = modalOverlay.getChildren().getFirst();
                    if ("aboutModalCard".equals(activeCard.getId())) {
                        closeModalOverlay();
                        event.consume();
                    } else if ("repoConfirmModalCard".equals(activeCard.getId())) {
                        Node back = activeCard.lookup("#repoConfirmBackButton");
                        if (back instanceof Button backButton) {
                            backButton.fire();
                            event.consume();
                        }
                    }
                }
            });
        }
        workspaceSplitPane.addEventFilter(Event.ANY, event -> {
            if (modalOverlay != null && modalOverlay.isVisible()
                    && (event instanceof KeyEvent
                    || event instanceof javafx.scene.input.MouseEvent
                    || event instanceof javafx.scene.input.ScrollEvent)) {
                event.consume();
            }
        });
        mapViewerController.attachSceneHost(appRoot);
        mapViewerController.attachDetailsPane(detailsPane);
        detailsPane.setOpacity(0);
        detailsPane.managedProperty().bind(detailsPane.visibleProperty());
        detailsPane.translateXProperty().bind(detailsPane.opacityProperty().negate().add(1).multiply(10));
        detailsFade.setNode(detailsPane);
        detailsFade.setInterpolator(Interpolator.EASE_BOTH);
        detailsFade.setOnFinished(event -> detailsPane.setVisible(detailsToggleButton.isSelected()));
        detailsToggleButton.selectedProperty().addListener((obs, before, open) -> transitionDetails(open));
        workspaceSplitPane.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            if (event.getCode() == KeyCode.ESCAPE && detailsToggleButton.isSelected()) {
                handleCloseDetails(null);
                event.consume();
            }
        });
        clearDetails();
        worldTreeView.setCellFactory(treeView -> new WorldTreeCell());
        worldTreeView.getSelectionModel().selectedItemProperty().addListener((observable, oldItem, item) -> {
            if (updatingTree || item == null || item.getValue().isGroup()) return;
            WorldInfo world = item.getValue().getWorldInfo();
            Path path = worldPath(world);
            if (!path.equals(openWorldPath)) {
                openWorldPath = path;
                showWorldDetails(world);
                mapViewerController.setWorld(world);
            }
        });
        worldSearch.textProperty().addListener((observable, oldText, text) -> updateWorldTree());
        sortByName.selectedProperty().addListener((observable, previous, selected) -> updateWorldTree());
        loadWorlds();
        boolean shouldShowFirstRunImport = false;
        try {
            shouldShowFirstRunImport = portableSettings.shouldShowFirstRunImport();
        } catch (IOException e) {
            LOGGER.debug("Skipping first-run import check due to I/O error", e);
        }
        if (shouldShowFirstRunImport) {
            Platform.runLater(() -> showFirstRunImportModal(this::startSilentUpdateCheckIfDue));
        } else {
            startSilentUpdateCheckIfDue();
        }
    }

    private void loadWorlds() {
        try {
            selectedRootPath = portableSettings.loadCustomSavesPath()
                    .orElseGet(WorldScanner::getDefaultGameRoot);
        } catch (IOException e) {
            LOGGER.warn("Failed to read portable settings", e);
            pendingScanWarning = "本地配置读取失败，已使用默认目录";
            selectedRootPath = WorldScanner.getDefaultGameRoot();
        }
        if (selectedRootPath == null || Files.notExists(selectedRootPath)) {
            libraryNotice = withScanWarning(FOLDER_NOT_FOUND);
            updateWorldTree();
            return;
        }
        startWorldScan();
    }

    @FXML
    private void handleRefreshLibrary() {
        startWorldScan();
    }

    private void startWorldScan() {
        if (activeScan != null || selectedRootPath == null) return;
        Path root = selectedRootPath;
        Map<String, List<WorldInfo>> previous = library;
        Task<WorldScanner.ScanResult> scan = new Task<>() {
            @Override
            protected WorldScanner.ScanResult call() {
                return WorldScanner.scanLibrary(root, previous);
            }
        };
        activeScan = scan;
        setScanBusy(true);
        scanStatusLabel.setText(SCANNING);
        scan.setOnSucceeded(event -> {
            if (activeScan != scan) return;
            activeScan = null;
            setScanBusy(false);
            applyScan(scan.getValue());
        });
        scan.setOnFailed(event -> {
            if (activeScan != scan) return;
            activeScan = null;
            setScanBusy(false);
            LOGGER.warn("Failed to scan {}", root, scan.getException());
            libraryNotice = withScanWarning(library.isEmpty()
                    ? "目录读取失败，可点击刷新重试" : "刷新未完成，保留上次列表");
            updateWorldTree();
        });
        Thread scanThread = new Thread(scan, "world-scanner");
        scanThread.setDaemon(true);
        scanThread.start();
    }

    private void applyScan(WorldScanner.ScanResult scan) {
        library = scan.withLastReadable(library);
        String notice = "";
        if (!scan.failedPaths().isEmpty()) {
            Path first = scan.failedPaths().iterator().next();
            String location = first.getFileName() == null ? first.toString() : first.getFileName().toString();
            notice = "读取未完成 · " + location;
            if (scan.failedPaths().size() > 1) notice += " 等 " + scan.failedPaths().size() + " 处";
            int retained = countWorlds(library) - countWorlds(scan.groups());
            if (retained > 0) notice += " · 保留 " + retained + " 个世界的上次信息";
        }
        if (openWorldPath != null) {
            WorldInfo current = library.values().stream().flatMap(List::stream)
                    .filter(world -> openWorldPath.equals(worldPath(world))).findFirst().orElse(null);
            if (current == null) {
                openWorldPath = null;
                clearDetails();
                notice = notice.isEmpty() ? "当前世界已不在此目录" : notice + " · 当前世界已不在此目录";
            } else {
                // The map owns the open browsing session. Only the library details use fresh metadata.
                showWorldDetails(current);
            }
        }
        libraryNotice = withScanWarning(notice);
        updateWorldTree();
    }

    private static Path worldPath(WorldInfo world) {
        return world.getFolderPath().toAbsolutePath().normalize();
    }

    private static String folderName(WorldInfo world) {
        Path name = world.getFolderPath().getFileName();
        return name == null ? world.getFolderPath().toString() : name.toString();
    }

    private void updateWorldTree() {
        String query = worldSearch.getText().strip().toLowerCase(Locale.ROOT);
        Collator chinese = Collator.getInstance(Locale.CHINA);
        Comparator<WorldInfo> byName = Comparator.comparing(WorldInfo::getLevelName, chinese)
                .thenComparing(MainController::folderName, chinese)
                .thenComparing(MainController::worldPath);
        Comparator<WorldInfo> order = sortByName.isSelected() ? byName
                : Comparator.comparingLong(WorldInfo::getLastPlayed).reversed().thenComparing(byName);
        TreeItem<WorldTreeNode> root = new TreeItem<>(WorldTreeNode.group("Root"));
        root.setExpanded(true);
        TreeItem<WorldTreeNode> selected = null;
        int visible = 0;
        for (var entry : library.entrySet()) {
            TreeItem<WorldTreeNode> group = new TreeItem<>(WorldTreeNode.group(entry.getKey()));
            group.setExpanded(true);
            List<WorldInfo> matches = entry.getValue().stream().filter(world ->
                    world.getLevelName().toLowerCase(Locale.ROOT).contains(query)
                            || folderName(world).toLowerCase(Locale.ROOT).contains(query))
                    .sorted(order).toList();
            for (WorldInfo world : matches) {
                TreeItem<WorldTreeNode> item = new TreeItem<>(WorldTreeNode.world(world));
                group.getChildren().add(item);
                if (worldPath(world).equals(openWorldPath)) selected = item;
            }
            if (!matches.isEmpty()) root.getChildren().add(group);
            visible += matches.size();
        }
        updatingTree = true;
        try {
            worldTreeView.getSelectionModel().clearSelection();
            worldTreeView.setRoot(root);
            worldTreeView.setShowRoot(false);
            if (selected != null) worldTreeView.getSelectionModel().select(selected);
        } finally {
            updatingTree = false;
        }
        if (activeScan != null) return;
        int total = countWorlds(library);
        String status;
        if (total == 0) {
            status = libraryNotice.isEmpty() ? NO_WORLDS : "";
        } else if (query.isEmpty()) {
            status = "已找到 " + total + " 个世界";
        } else {
            status = "显示 " + visible + " / " + total + " 个世界";
        }
        scanStatusLabel.setText(joinStatus(status, libraryNotice));
    }

    private void setScanBusy(boolean busy) {
        chooseFolderButton.setDisable(busy);
        refreshLibraryButton.setDisable(busy);
        scanProgressIndicator.setManaged(busy);
        scanProgressIndicator.setVisible(busy);
    }

    private String withScanWarning(String status) {
        if (pendingScanWarning == null) return status;
        String combined = joinStatus(status, pendingScanWarning);
        pendingScanWarning = null;
        return combined;
    }

    private static String joinStatus(String status, String notice) {
        if (status.isEmpty()) return notice;
        return notice.isEmpty() ? status : status + " · " + notice;
    }

    static int countWorlds(Map<String, List<WorldInfo>> groupedWorlds) {
        return groupedWorlds.values().stream().mapToInt(List::size).sum();
    }

    @FXML
    private void handleToggleSidebar(ActionEvent event) {
        if (workspaceSplitPane.getItems().contains(worldSidebar)) {
            sidebarPosition = workspaceSplitPane.getDividerPositions()[0];
            workspaceSplitPane.getItems().remove(worldSidebar);
        } else {
            workspaceSplitPane.getItems().add(0, worldSidebar);
            workspaceSplitPane.setDividerPositions(sidebarPosition);
        }
    }

    @FXML
    private void handleCloseDetails(ActionEvent event) {
        detailsToggleButton.setSelected(false);
        detailsToggleButton.requestFocus();
    }

    private void transitionDetails(boolean open) {
        double from = detailsPane.getOpacity();
        double target = open ? 1 : 0;
        detailsFade.stop();
        detailsPane.setOpacity(from);
        detailsPane.setMouseTransparent(!open);
        if (open) copyPathButton.setText("复制");
        var scene = detailsPane.getScene();
        if (from == target || scene == null || scene.getWindow() == null || !scene.getWindow().isShowing()) {
            detailsPane.setOpacity(target);
            detailsPane.setVisible(open);
            return;
        }
        detailsPane.setVisible(true);
        detailsFade.setFromValue(from);
        detailsFade.setToValue(target);
        detailsFade.setDuration(Duration.millis(Math.abs(target - from) * (open ? 150 : 100)));
        detailsFade.playFromStart();
    }

    @FXML
    private void handleCopyPath() {
        var content = new ClipboardContent();
        content.putString(folderPathLabel.getText());
        try {
            boolean copied = Clipboard.getSystemClipboard().setContent(content);
            copyPathButton.setText(copied ? "已复制" : "重试");
        } catch (RuntimeException failure) {
            LOGGER.warn("Could not copy world folder path", failure);
            copyPathButton.setText("重试");
        }
    }

    @FXML
    public void handleChooseFolder(ActionEvent event) {
        DirectoryChooser chooser = new DirectoryChooser();
        chooser.setTitle(CHOOSE_FOLDER_TITLE);
        if (selectedRootPath != null) {
            File currentDirectory = selectedRootPath.toFile();
            if (currentDirectory.exists() && currentDirectory.isDirectory()) {
                chooser.setInitialDirectory(currentDirectory);
            }
        }
        File selectedDirectory = chooser.showDialog(worldTreeView.getScene().getWindow());
        if (selectedDirectory == null) {
            return;
        }
        Path nextRoot = selectedDirectory.toPath().toAbsolutePath().normalize();
        try {
            portableSettings.saveCustomSavesPath(nextRoot);
        } catch (IOException e) {
            LOGGER.error("Failed to save portable settings", e);
            pendingScanWarning = "目录可用，但无法保存到本地配置";
        }
        useLibraryRoot(nextRoot);
    }

    private void useLibraryRoot(Path nextRoot) {
        if (!nextRoot.equals(selectedRootPath)) {
            openWorldPath = null;
            library = Map.of();
            libraryNotice = "";
            clearDetails();
            worldSearch.clear();
            updateWorldTree();
        }
        selectedRootPath = nextRoot;
        startWorldScan();
    }

    static String displayVersion(String versionName) {
        if (versionName == null || versionName.isBlank() || "Unknown".equals(versionName)) {
            return UNKNOWN;
        }
        if (LevelDatReader.LEGACY_PRE_1_9_VERSION.equals(versionName)) {
            return "1.9 以前";
        }
        return versionName;
    }

    private void showWorldDetails(WorldInfo info) {
        if (info == null) {
            clearDetails();
            return;
        }
        worldNameLabel.setText(info.getLevelName());
        worldNameLabel.setTooltip(new Tooltip(info.getLevelName()));
        String version = displayVersion(info.getVersionName());
        versionLabel.setText(version);
        String folder = folderName(info);
        String summary = version + " · " + (info.isParsed() ? "只读浏览" : PARSE_FAILED);
        worldSummaryLabel.setText(folder.equals(info.getLevelName()) ? summary : summary + " · " + folder);
        String path = worldPath(info).toString();
        worldSummaryLabel.setTooltip(new Tooltip(path));
        if (!path.equals(folderPathLabel.getText())) detailsPane.setVvalue(0);
        folderPathLabel.setText(path);
        folderPathLabel.setTooltip(new Tooltip(path));
        copyPathButton.setText("复制");
        copyPathButton.setDisable(false);
        if (!info.isParsed()) {
            gameModeLabel.setText(PARSE_FAILED);
            folderCreationTimeLabel.setText(PARSE_FAILED);
            lastPlayedLabel.setText(PARSE_FAILED);
            gameTimeLabel.setText(PARSE_FAILED);
            seedLabel.setText(PARSE_FAILED);
            spawnPosLabel.setText(PARSE_FAILED);
            playerPosLabel.setText(PARSE_FAILED);
            return;
        }
        String mode = switch (info.getGameType()) {
            case SURVIVAL -> "生存";
            case CREATIVE -> "创造";
            case ADVENTURE -> "冒险";
            case SPECTATOR -> "旁观";
        };
        gameModeLabel.setText(info.isHardcore() ? mode + "（极限）" : mode);
        folderCreationTimeLabel.setText(info.isFolderCreationTimeAvailable()
                ? DATE_FORMAT.format(new Date(info.getFolderCreationTime()))
                : UNKNOWN);
        lastPlayedLabel.setText(info.getLastPlayed() > 0
                ? DATE_FORMAT.format(new Date(info.getLastPlayed()))
                : UNKNOWN);
        gameTimeLabel.setText(formatGameTime(info.getGameTime()));
        seedLabel.setText(info.isSeedAvailable()
                ? String.valueOf(info.getRandomSeed())
                : UNKNOWN);
        spawnPosLabel.setText(info.isSpawnPositionAvailable()
                ? String.format("%d, %d, %d", info.getSpawnX(), info.getSpawnY(), info.getSpawnZ())
                : UNKNOWN);
        playerPosLabel.setText(info.isPlayerPositionAvailable()
                ? String.format("%.1f, %.1f, %.1f",
                        info.getPlayerX(), info.getPlayerY(), info.getPlayerZ())
                : UNKNOWN);
    }

    private void clearDetails() {
        if (mapViewerController != null) {
            mapViewerController.clear();
        }
        worldNameLabel.setText(NO_SELECTION);
        worldNameLabel.setTooltip(null);
        worldSummaryLabel.setText("无需启动 Minecraft，即可浏览已有世界");
        worldSummaryLabel.setTooltip(null);
        folderPathLabel.setText(NOT_AVAILABLE);
        folderPathLabel.setTooltip(null);
        copyPathButton.setText("复制");
        copyPathButton.setDisable(true);
        detailsPane.setVvalue(0);
        versionLabel.setText(NOT_AVAILABLE);
        gameModeLabel.setText(NOT_AVAILABLE);
        folderCreationTimeLabel.setText(NOT_AVAILABLE);
        lastPlayedLabel.setText(NOT_AVAILABLE);
        gameTimeLabel.setText(NOT_AVAILABLE);
        seedLabel.setText(NOT_AVAILABLE);
        spawnPosLabel.setText(NOT_AVAILABLE);
        playerPosLabel.setText(NOT_AVAILABLE);
    }

    static String formatPreviewStatus(PreviewGenerationResult result) {
        String quality = result.failedChunks() == 0
                ? "已生成"
                : "已生成，" + result.failedChunks() + " 个区块失败";
        return String.format(
                "%s · 中心 %d, %d · %d 个区块",
                quality,
                result.center().x(),
                result.center().z(),
                result.sampledChunks());
    }

    static String formatPreviewStatus(
            PreviewGenerationResult result,
            PreviewRequest request) {
        String quality = result.failedChunks() == 0
                ? "已生成"
                : "已生成，" + result.failedChunks() + " 个区块失败";
        return String.format(
                "%s · %s · %s · 中心 %d, %d · %d 个区块",
                quality,
                request.dimension().displayName(),
                request.layer(),
                result.center().x(),
                result.center().z(),
                result.sampledChunks());
    }

    static boolean shouldShowPreviewPlaceholder(boolean imagePresent) {
        return !imagePresent;
    }

    static boolean shouldSkipLayerRequest(
            PreviewLayer requestedLayer,
            PreviewLayer selectedLayer,
            boolean imagePresent) {
        return imagePresent && requestedLayer.equals(selectedLayer);
    }

    static PreviewLayer layerForSlider(
            DimensionHeightRange heightRange,
            double sliderValue) {
        return heightRange.bandContaining(sliderCoordinate(heightRange, sliderValue));
    }

    static int sliderCoordinate(
            DimensionHeightRange heightRange,
            double sliderValue) {
        if (heightRange == null) {
            throw new IllegalArgumentException("heightRange must not be null");
        }
        if (!Double.isFinite(sliderValue)) {
            return heightRange.minY();
        }
        long floored = (long) Math.floor(sliderValue);
        return (int) Math.max(
                heightRange.minY(),
                Math.min(heightRange.maxY(), floored));
    }

    static String formatLayerSliderLabel(
            DimensionHeightRange heightRange,
            double sliderValue) {
        int y = sliderCoordinate(heightRange, sliderValue);
        PreviewLayer layer = heightRange.bandContaining(y);
        return String.format("Y %d · 区间 Y %d - %d", y, layer.minY(), layer.maxY());
    }

    static String formatGameTime(long ticks) {
        long totalMinutes = Math.max(0, ticks) / 20 / 60;
        long days = totalMinutes / (24 * 60);
        long hours = totalMinutes % (24 * 60) / 60;
        long minutes = totalMinutes % 60;
        if (days > 0) {
            return String.format("%d 天 %d 小时 %d 分钟", days, hours, minutes);
        }
        if (hours > 0) {
            return String.format("%d 小时 %d 分钟", hours, minutes);
        }
        return String.format("%d 分钟", minutes);
    }

    static record DimensionPreviewState(
            DimensionHeightRange heightRange,
            int sliderY,
            PreviewLayer selectedLayer) {
        DimensionPreviewState withSliderY(int nextSliderY) {
            return new DimensionPreviewState(heightRange, nextSliderY, selectedLayer);
        }
    }

    static final class DimensionPreviewStateStore {
        private final Map<String, DimensionPreviewState> states = new HashMap<>();

        DimensionPreviewState get(WorldDimension dimension) {
            return states.get(dimension.id());
        }

        void put(WorldDimension dimension, DimensionPreviewState state) {
            states.put(dimension.id(), state);
        }

        void clear() {
            states.clear();
        }
    }
}
