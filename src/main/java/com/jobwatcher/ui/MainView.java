package com.jobwatcher.ui;

import com.jobwatcher.config.AppConfig.UiSettings;
import com.jobwatcher.config.TablePreferences;
import com.jobwatcher.core.PollScheduler;
import com.jobwatcher.model.StoredVacancy;

import javafx.application.Platform;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.collections.FXCollections;
import javafx.collections.ListChangeListener;
import javafx.collections.ObservableList;
import javafx.collections.transformation.FilteredList;
import javafx.collections.transformation.SortedList;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.CheckMenuItem;
import javafx.scene.control.ComboBox;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.control.RadioMenuItem;
import javafx.scene.control.SelectionMode;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.SplitPane;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableRow;
import javafx.scene.control.TableView;
import javafx.scene.control.TextArea;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.util.StringConverter;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Function;

/** Узлы JavaFX создаются в потоке приложения JavaFX. */
public final class MainView implements AutoCloseable {
    private static final String NO_CATEGORIES = "Нет категорий";
    private static final String RUN_ON_START_STATUS_PREFIX = "Обновление при старте";
    private static final String MARK_VIEWED = "Отметить просмотренными";
    private static final String MARK_UNVIEWED = "Отметить непросмотренными";
    private static final double COMPACT_FILTER_BAR_WIDTH = 760;
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter
            .ofPattern("dd.MM.yyyy HH:mm:ss").withZone(ZoneId.systemDefault());

    private final Path configPath;
    private final Consumer<String> openUrl;
    private final Parent root;
    private final ThemePreferences themePreferences;
    private final ObservableList<StoredVacancy> rows = FXCollections.observableArrayList();
    private final FilteredList<StoredVacancy> filteredRows = new FilteredList<>(rows, row -> false);
    private final SortedList<StoredVacancy> sortedRows = new SortedList<>(filteredRows);
    private final TableView<StoredVacancy> table = new TableView<>(sortedRows);
    private final TextArea log = new TextArea();
    private final Button refresh = new Button();
    private final Tooltip refreshTooltip = new Tooltip();
    private final MenuItem openConfig = new MenuItem("Открыть конфиг");
    private final MenuItem openData = new MenuItem("Открыть папку data");
    private final ToggleGroup themes = new ToggleGroup();
    private final Map<String, RadioMenuItem> themeItems = Map.of(
            "light", themeItem("Светлая"), "gray", themeItem("Серая"), "oled", themeItem("Тёмная (OLED)"));
    private final Menu themeMenu = new Menu("Тема", null,
            themeItems.get("light"), themeItems.get("gray"), themeItems.get("oled"));
    private final MenuButton menu = new MenuButton("☰", null, openConfig, openData, new SeparatorMenuItem(), themeMenu);
    private final Button markSelection = new Button(MARK_VIEWED);
    private final CheckBox onlyNew = new CheckBox("Только новые");
    private final CheckBox runOnStart = new CheckBox("Обновлять при старте");
    private final CheckMenuButton categoryBox = new CheckMenuButton("Нет категорий");
    private final CheckMenuButton sourceBox = new CheckMenuButton("Нет источников");
    private final CheckMenuButton channelBox = new CheckMenuButton("Нет каналов");
    private final ComboBox<String> intervalBox = new ComboBox<>();
    private final Tooltip categoryTooltip = new Tooltip();
    private final Label status = new Label("Статус: ожидание");
    private final Label emptyState = new Label("Вакансий пока нет");
    private final Label counts = new Label("Всего: 0 | Новые: 0 | Показано: 0");
    private final Label interval = new Label("Интервал: —");
    private final Label lastUpdate = new Label("Последнее обновление: —");
    private final Label nextUpdate = new Label("Следующее обновление: —");
    private final AtomicLong snapshotSequence = new AtomicLong();
    private final ExecutorService desktopExecutor = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "job-watcher-desktop");
        thread.setDaemon(true);
        return thread;
    });

    private PollScheduler scheduler;
    private Stage window;
    private Path dataDir;
    private UiSettings uiSettings = UiSettings.defaults();
    private Map<String, String> categoryLabels = Map.of();
    private Set<String> hiddenColumns = Set.of();
    private List<String> levelCatalog = UiLogic.levelCatalog(List.of());
    private Set<String> levelFilter = Set.of();
    private Set<String> companyFilter = Set.of();
    private String currentTheme;
    private boolean running;
    private volatile boolean closed;
    private boolean initialized;
    private boolean applyingSnapshot;
    private boolean runOnStartFromState;
    private boolean runOnStartPending;
    private long runOnStartRequestAfter;
    private boolean themeOverridden;
    private boolean hiddenColumnsOverridden;
    private boolean levelFilterOverridden;
    private boolean companyFilterOverridden;
    private boolean windowCentered;
    private boolean intervalEnterPressed;
    private String intervalEditorBaseline = "";
    private long newCount;

    public MainView(Path configPath, Consumer<String> openUrl) {
        this.configPath = Objects.requireNonNull(configPath).toAbsolutePath();
        this.openUrl = Objects.requireNonNull(openUrl);
        themePreferences = new ThemePreferences(this.configPath,
                message -> appendLog(formatDate(Instant.now()) + " " + message));
        configureTable();
        configureActions();
        root = createContent();
        showTheme(uiSettings.theme());
        updatePathActions();
        updateButtons();
    }

    public Parent root() {
        return root;
    }

    public void bindWindow(Stage window) {
        Objects.requireNonNull(window);
        onFx(() -> {
            if (closed) return;
            this.window = window;
            applyWindowSize(true, true);
        });
    }

    public void bind(PollScheduler scheduler) {
        Objects.requireNonNull(scheduler);
        onFx(() -> {
            if (closed) return;
            this.scheduler = scheduler;
            updateButtons();
        });
    }

    public void update(PollScheduler.State state) {
        if (closed) return;
        long sequence = snapshotSequence.incrementAndGet();
        List<StoredVacancy> vacancies = List.copyOf(state.vacancies());
        onFx(() -> {
            if (!closed) applyState(state, vacancies, sequence);
        });
    }

    public void appendLog(String line) {
        if (closed) return;
        onFx(() -> {
            if (!closed) appendLogOnFx(Objects.requireNonNullElse(line, ""));
        });
    }

    @Override
    public void close() {
        closed = true;
        desktopExecutor.shutdownNow();
        themePreferences.close();
    }

    private Parent createContent() {
        refresh.getStyleClass().add("primary-action");
        menu.getStyleClass().add("menu-trigger");
        for (Region control : List.of(refresh, markSelection, menu, onlyNew, runOnStart, intervalBox)) {
            control.setMinWidth(Region.USE_PREF_SIZE);
        }
        FlowPane actions = flow(refresh, markSelection);
        HBox actionBar = new HBox(8, actions, menu);
        actionBar.setAlignment(Pos.TOP_RIGHT);
        HBox.setHgrow(actions, Priority.ALWAYS);
        HBox categories = labeled("Категории:", categoryBox);
        // Подсказка остаётся доступной над группой, когда меню отключено.
        Tooltip.install(categories, categoryTooltip);
        FlowPane controls = flow(labeled("Источники:", sourceBox), categories,
                labeled("Автоопрос:", intervalBox), labeled("Каналы:", channelBox));
        HBox checkboxes = new HBox(8, onlyNew, runOnStart);
        checkboxes.setAlignment(Pos.TOP_RIGHT);
        checkboxes.setMaxWidth(Region.USE_PREF_SIZE);
        BorderPane.setAlignment(checkboxes, Pos.TOP_RIGHT);
        BorderPane filterBar = new BorderPane(controls, null, checkboxes, null, null);
        BorderPane.setMargin(checkboxes, new Insets(0, 0, 0, 8));
        filterBar.widthProperty().addListener((property, previous, width) -> {
            if (width.doubleValue() < COMPACT_FILTER_BAR_WIDTH && filterBar.getBottom() == null) {
                filterBar.setRight(null);
                BorderPane.setMargin(checkboxes, new Insets(4, 0, 0, 0));
                filterBar.setBottom(checkboxes);
            } else if (width.doubleValue() >= COMPACT_FILTER_BAR_WIDTH && filterBar.getRight() == null) {
                filterBar.setBottom(null);
                BorderPane.setMargin(checkboxes, new Insets(0, 0, 0, 8));
                filterBar.setRight(checkboxes);
            }
        });
        // На узком окне фильтры переносятся целиком, длинные подписи не растягивают панель.
        var pickerWidth = controls.widthProperty().multiply(0.3).map(width ->
                Math.clamp(width.doubleValue(), 156, 220));
        for (CheckMenuButton picker : List.of(sourceBox, categoryBox, channelBox)) {
            picker.setMinWidth(136);
            picker.prefWidthProperty().bind(pickerWidth);
            picker.maxWidthProperty().bind(pickerWidth);
        }
        for (CheckMenuButton picker : List.of(sourceBox, channelBox)) {
            var summary = new Tooltip();
            summary.textProperty().bind(picker.textProperty());
            picker.setTooltip(summary);
        }
        intervalBox.setPrefWidth(128);
        VBox toolbar = new VBox(6, actionBar, filterBar);
        toolbar.getStyleClass().add("app-toolbar");
        FlowPane information = flow(counts, interval, lastUpdate, nextUpdate);
        information.getStyleClass().add("info-bar");

        table.getStyleClass().add("vacancy-table");
        emptyState.getStyleClass().add("empty-state");
        emptyState.setWrapText(true);
        table.setPlaceholder(emptyState);

        log.setEditable(false);
        log.setPrefRowCount(8);
        log.getStyleClass().add("journal-area");
        Label journalTitle = new Label("Журнал");
        journalTitle.getStyleClass().add("section-label");
        journalTitle.setLabelFor(log);
        VBox journal = new VBox(4, journalTitle, log);
        journal.setMinHeight(0);
        VBox.setVgrow(log, Priority.ALWAYS);
        SplitPane split = new SplitPane(table, journal);
        split.setOrientation(Orientation.VERTICAL);
        split.setDividerPositions(0.78);

        status.getStyleClass().add("status-message");
        status.setWrapText(true);
        HBox statusBar = new HBox(status);
        statusBar.getStyleClass().add("status-bar");
        BorderPane content = new BorderPane(split, new VBox(6, toolbar, information), null, statusBar, null);
        content.getStyleClass().add("app-shell");
        content.setPadding(new Insets(8));
        BorderPane.setMargin(split, new Insets(8, 0, 8, 0));
        return content;
    }

    private static FlowPane flow(Node... items) {
        FlowPane pane = new FlowPane(8, 4, items);
        pane.setAlignment(Pos.CENTER_LEFT);
        pane.setMinWidth(0);
        return pane;
    }

    private static HBox labeled(String text, Node control) {
        Label label = new Label(text);
        label.setMinWidth(Region.USE_PREF_SIZE);
        label.setLabelFor(control);
        HBox group = new HBox(4, label, control);
        group.setAlignment(Pos.CENTER_LEFT);
        return group;
    }

    private RadioMenuItem themeItem(String label) {
        RadioMenuItem item = new RadioMenuItem(label);
        item.setToggleGroup(themes);
        return item;
    }

    private void showTheme(String value) {
        currentTheme = value;
        themes.selectToggle(themeItems.get(value));
        ThemeSupport.apply(root, value);
    }

    private void configureActions() {
        refresh.setTooltip(refreshTooltip);
        refresh.setOnAction(event -> {
            var action = UiLogic.pollButton(running, scheduler != null);
            if (!action.enabled()) return;
            if (action.cancel()) {
                runSchedulerAction("Не удалось отменить опрос вакансий", PollScheduler::cancelCurrent);
            } else {
                runSchedulerAction("Не удалось обновить вакансии", PollScheduler::refreshNow);
            }
        });
        menu.setAccessibleText("Меню приложения");
        menu.setTooltip(new Tooltip("Меню"));
        menu.setOnShowing(event -> updatePathActions());
        openConfig.setOnAction(event -> openPath("notepad.exe", configPath, "Не удалось открыть конфиг"));
        openData.setOnAction(event -> openPath("explorer.exe", dataDir, "Не удалось открыть папку data"));
        themeItems.forEach((value, item) -> item.setOnAction(event -> applyTheme(value)));
        markSelection.setOnAction(event -> {
            var action = UiLogic.markAction(table.getSelectionModel().getSelectedItems());
            if (dataDir == null || running || action.keys().isEmpty()) return;
            runSchedulerAction("Не удалось отметить вакансии",
                    current -> current.setViewed(dataDir, action.keys(), action.viewed()));
        });

        Tooltip.install(sourceBox, new Tooltip("Показывать и опрашивать только отмеченные источники"));
        Tooltip.install(channelBox, new Tooltip("Отправлять уведомления только через отмеченные каналы"));
        categoryBox.addChangeListener(this::applyPollSelection);
        sourceBox.addChangeListener(this::applyPollSelection);
        channelBox.addChangeListener(this::applyChannelSelection);
        onlyNew.selectedProperty().addListener((property, previous, selected) -> applyFilters());
        runOnStart.setOnAction(event -> applyRunOnStart());

        intervalBox.setEditable(true);
        intervalBox.setTooltip(new Tooltip("Выберите интервал или введите, например, 30m, 1h30m, 1d или 45mi и нажмите Enter."));
        intervalBox.setConverter(new StringConverter<>() {
            @Override public String toString(String value) { return value; }

            // JavaFX автоматически фиксирует текст при потере фокуса. Применяем его только по Enter.
            @Override public String fromString(String text) { return intervalBox.getValue(); }
        });
        intervalBox.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            if (event.getCode() == KeyCode.ENTER && !intervalBox.isShowing()) {
                intervalEnterPressed = true;
                event.consume();
            }
        });
        intervalBox.addEventFilter(KeyEvent.KEY_RELEASED, event -> {
            if (event.getCode() != KeyCode.ENTER || intervalBox.isShowing()) return;
            boolean apply = intervalEnterPressed;
            intervalEnterPressed = false;
            event.consume();
            if (apply) applyIntervalText(intervalBox.getEditor().getText());
        });
        intervalBox.focusedProperty().addListener((property, previous, focused) -> {
            if (!focused) intervalEnterPressed = false;
        });
        intervalBox.valueProperty().addListener((property, previous, selected) -> {
            if (selected != null && intervalBox.getItems().contains(selected)) applyIntervalText(selected);
        });
    }

    private void configureTable() {
        TableColumn<StoredVacancy, Boolean> newColumn = column("new", "Новое", 74, StoredVacancy::isNew);
        newColumn.setStyle("-fx-alignment: CENTER;");
        newColumn.setCellFactory(ignored -> textCell(value -> Boolean.TRUE.equals(value) ? "✓" : ""));
        TableColumn<StoredVacancy, Instant> dateColumn = column("date", "Дата", 155, row -> row.vacancy().publishedAt());
        dateColumn.setComparator(UiLogic.dateComparator());
        dateColumn.setCellFactory(ignored -> textCell(MainView::formatDate));
        table.getColumns().setAll(List.of(
                newColumn,
                column("source", "Источник", 90, row -> row.vacancy().source()),
                column("category", "Категория", 124, row -> UiLogic.categoryLabel(row.vacancy().category(), categoryLabels)),
                titleColumn(),
                column("company", "Компания", 145, row -> row.vacancy().company()),
                column("salary", "Зарплата", 130, row -> row.vacancy().salary()),
                column("city", "Город", 120, row -> row.vacancy().city()),
                dateColumn,
                column("query", "Запрос", 175, row -> row.vacancy().query()),
                column("level", "Уровень", 92, row -> row.vacancy().level())));
        table.getColumns().forEach(column -> {
            ContextMenu headerMenu = new ContextMenu();
            // JavaFX не вызывает onShowing для изначально пустого ContextMenu.
            rebuildHeaderMenu(headerMenu, column);
            headerMenu.setOnShowing(event -> rebuildHeaderMenu(headerMenu, column));
            column.setContextMenu(headerMenu);
        });
        table.setColumnResizePolicy(TableView.UNCONSTRAINED_RESIZE_POLICY);
        table.widthProperty().addListener((observable, old, width) -> growTitleColumn());
        sortedRows.comparatorProperty().bind(table.comparatorProperty());
        newColumn.setSortType(TableColumn.SortType.DESCENDING);
        dateColumn.setSortType(TableColumn.SortType.DESCENDING);
        table.getSortOrder().setAll(List.of(newColumn, dateColumn));

        table.getSelectionModel().setSelectionMode(SelectionMode.MULTIPLE);
        table.getSelectionModel().getSelectedItems().addListener((ListChangeListener<StoredVacancy>) change -> {
            if (!applyingSnapshot) updateButtons();
        });
        table.setRowFactory(ignored -> {
            TableRow<StoredVacancy> row = new TableRow<>();
            row.setOnMouseClicked(event -> {
                if (!row.isEmpty() && event.getButton() == MouseButton.PRIMARY && event.getClickCount() == 2) {
                    openVacancy(row.getItem());
                }
            });
            return row;
        });
        table.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            if (event.getCode() == KeyCode.A && event.isShortcutDown()) {
                table.getSelectionModel().selectAll();
                event.consume();
            } else if (event.getCode() == KeyCode.ENTER) {
                var selection = table.getSelectionModel();
                int focused = table.getFocusModel().getFocusedIndex();
                if (selection.isSelected(focused)) {
                    openVacancy(table.getFocusModel().getFocusedItem());
                } else if (!selection.isEmpty()) {
                    openVacancy(selection.getSelectedItems().getFirst());
                }
                event.consume();
            }
        });
    }

    private static <T> TableColumn<StoredVacancy, T> column(String id, String title, double width,
                                                            Function<StoredVacancy, T> value) {
        TableColumn<StoredVacancy, T> column = new TableColumn<>(title);
        column.setId(id);
        column.setMinWidth(width);
        column.setPrefWidth(width);
        column.setCellValueFactory(cell -> new ReadOnlyObjectWrapper<>(value.apply(cell.getValue())));
        return column;
    }

    private TableColumn<StoredVacancy, String> titleColumn() {
        var title = column(TablePreferences.TITLE, "Название", 180, row -> row.vacancy().title());
        title.setPrefWidth(235);
        return title;
    }

    private void growTitleColumn() {
        var columns = table.getVisibleLeafColumns();
        var title = columns.stream().filter(column -> TablePreferences.TITLE.equals(column.getId())).findFirst().orElse(null);
        if (title == null) return;
        double others = columns.stream().filter(column -> column != title).mapToDouble(TableColumn::getWidth).sum();
        title.setPrefWidth(Math.max(title.getMinWidth(), table.getWidth() - others - 24));
    }

    private void rebuildHeaderMenu(ContextMenu menu, TableColumn<StoredVacancy, ?> clickedColumn) {
        MenuItem hide = new MenuItem("Скрыть колонку «" + clickedColumn.getText() + "»");
        hide.setDisable(TablePreferences.TITLE.equals(clickedColumn.getId()));
        hide.setOnAction(event -> setColumnHidden(clickedColumn.getId(), true));
        Menu columns = new Menu("Колонки");
        for (var column : table.getColumns()) {
            CheckMenuItem item = new CheckMenuItem(column.getText());
            item.setSelected(column.isVisible());
            item.setDisable(TablePreferences.TITLE.equals(column.getId()));
            item.setOnAction(event -> setColumnHidden(column.getId(), !item.isSelected()));
            columns.getItems().add(item);
        }
        MenuItem companies = new MenuItem("Фильтр по компании…");
        companies.setOnAction(event -> showCompanyFilter());
        menu.getItems().setAll(hide, new SeparatorMenuItem(), columns, createLevelMenu(), companies);
        if (!companyFilter.isEmpty()) {
            MenuItem resetCompanies = new MenuItem("Сбросить фильтр по компании");
            resetCompanies.setOnAction(event -> setCompanyFilter(Set.of()));
            menu.getItems().add(resetCompanies);
        }
    }

    private void showCompanyFilter() {
        if (closed || root.getScene() == null) return;
        var owner = root.getScene().getWindow();
        if (owner == null || !owner.isShowing()) return;
        CompanyFilterDialog.show(owner, currentTheme, UiLogic.companyNames(rows), companyFilter, this::setCompanyFilter);
    }

    private Menu createLevelMenu() {
        Menu levels = new Menu("Фильтр");
        MenuItem reset = new MenuItem("Сбросить фильтр");
        reset.setDisable(levelFilter.isEmpty());
        reset.setOnAction(event -> setLevelFilter(Set.of()));
        levels.getItems().addAll(reset, new SeparatorMenuItem());
        for (String id : levelCatalog) {
            CheckMenuItem item = new CheckMenuItem(levelLabel(id));
            item.setSelected(levelFilter.contains(id));
            item.setOnAction(event -> {
                Set<String> next = new HashSet<>(levelFilter);
                if (item.isSelected()) next.add(id);
                else next.remove(id);
                setLevelFilter(next);
            });
            levels.getItems().add(item);
        }
        return levels;
    }

    private static String levelLabel(String id) {
        return switch (id) {
            case "junior" -> "Junior";
            case "middle" -> "Middle";
            case "senior" -> "Senior";
            case "lead" -> "Lead";
            case "intern" -> "Intern";
            case TablePreferences.UNGRADED -> "Без уровня";
            default -> id;
        };
    }

    private void setColumnHidden(String id, boolean hidden) {
        if (closed || TablePreferences.TITLE.equals(id)) return;
        Set<String> next = new HashSet<>(hiddenColumns);
        if (!(hidden ? next.add(id) : next.remove(id))) return;
        List<String> normalized = TablePreferences.normalizeHidden(
                TablePreferences.COLUMN_IDS.stream().filter(next::contains).toList());
        Selection selection = captureSelection();
        applyingSnapshot = true;
        try {
            applyColumnVisibility(Set.copyOf(normalized));
            restoreSelection(selection);
        } finally {
            applyingSnapshot = false;
            updateButtons();
        }
        hiddenColumnsOverridden = true;
        themePreferences.saveHiddenColumns(normalized);
    }

    private boolean applyColumnVisibility(Set<String> hidden) {
        if (hiddenColumns.equals(hidden)) return false;
        hiddenColumns = hidden;
        table.getColumns().forEach(column -> column.setVisible(!hiddenColumns.contains(column.getId())));
        // JavaFX не удаляет скрытые колонки из порядка сортировки автоматически.
        table.getSortOrder().removeIf(column -> hiddenColumns.contains(column.getId()));
        growTitleColumn();
        return true;
    }

    private List<String> availableLevelChoices(Set<String> selected) {
        return levelCatalog.stream().filter(selected::contains).toList();
    }

    private void setLevelFilter(Set<String> selected) {
        if (closed) return;
        List<String> normalized = availableLevelChoices(selected);
        Set<String> next = Set.copyOf(normalized);
        if (next.equals(levelFilter)) return;
        levelFilter = next;
        levelFilterOverridden = true;
        applyFilters();
        appendLog(formatDate(Instant.now()) + " " + (normalized.isEmpty()
                ? "Фильтр по уровню сброшен" : "Фильтр по уровню: " + String.join(", ", normalized)));
        themePreferences.saveLevelFilter(normalized);
    }

    private void setCompanyFilter(Set<String> selected) {
        if (closed) return;
        List<String> normalized = TablePreferences.normalizeCompanies(selected);
        Set<String> next = Set.copyOf(normalized);
        if (next.equals(companyFilter)) return;
        companyFilter = next;
        companyFilterOverridden = true;
        applyFilters();
        appendLog(formatDate(Instant.now()) + " " + (next.isEmpty()
                ? "Фильтр по компаниям сброшен" : "Фильтр по компаниям: выбрано " + next.size()));
        themePreferences.saveCompanyFilter(normalized);
    }

    private static <T> TableCell<StoredVacancy, T> textCell(Function<T, String> format) {
        return new TableCell<>() {
            @Override
            protected void updateItem(T value, boolean empty) {
                super.updateItem(value, empty);
                setText(empty ? null : format.apply(value));
            }
        };
    }

    private void applyState(PollScheduler.State state, List<StoredVacancy> vacancies, long sequence) {
        applyingSnapshot = true;
        try {
            boolean dataDirChanged = !Objects.equals(dataDir, state.dataDir());
            Selection selected = dataDirChanged ? new Selection(Set.of(), null) : captureSelection();
            dataDir = state.dataDir();
            running = state.running();
            if (dataDirChanged) updatePathActions();
            runOnStartFromState = state.runOnStart();
            String schedulerStatus = Objects.requireNonNullElse(state.status(), "—");
            // Снимки опроса могут прийти раньше ответа на запись.
            if (!runOnStartPending || (sequence > runOnStartRequestAfter
                    && schedulerStatus.startsWith(RUN_ON_START_STATUS_PREFIX))) {
                runOnStartPending = false;
                runOnStart.setSelected(runOnStartFromState);
            }
            if (!themeOverridden && !Objects.equals(currentTheme, state.uiSettings().theme())) {
                showTheme(state.uiSettings().theme());
            }
            // Локальный выбор не отменяется устаревшим снимком планировщика.
            boolean columnsChanged = !hiddenColumnsOverridden && applyColumnVisibility(
                    Set.copyOf(TablePreferences.normalizeHidden(state.uiSettings().hiddenColumns())));
            Set<String> previousLevels = levelFilter;
            levelCatalog = UiLogic.levelCatalog(state.levelWords());
            Set<String> requestedLevels = levelFilterOverridden ? levelFilter
                    : Set.copyOf(TablePreferences.normalizeLevels(state.uiSettings().levelFilter()));
            levelFilter = Set.copyOf(availableLevelChoices(requestedLevels));
            Set<String> previousCompanies = companyFilter;
            if (!companyFilterOverridden) {
                companyFilter = Set.copyOf(TablePreferences.normalizeCompanies(state.uiSettings().companyFilter()));
            }

            Set<String> previousCategories = categoryBox.getSelectedIds();
            Set<String> previousSources = sourceBox.getSelectedIds();
            categoryBox.setItems(state.categoryLabels());
            sourceBox.setItems(state.sourceLabels());
            channelBox.setItems(state.channelLabels());
            // Снимки планировщика могут отставать от действий пользователя.
            if (!initialized) {
                categoryBox.setSelectedIds(state.activeCategoryIds());
                sourceBox.setSelectedIds(state.activeSourceIds());
                channelBox.setSelectedIds(state.activeChannelIds());
            }
            boolean filterChanged = !initialized || !previousCategories.equals(categoryBox.getSelectedIds())
                    || !previousSources.equals(sourceBox.getSelectedIds()) || !previousLevels.equals(levelFilter)
                    || !previousCompanies.equals(companyFilter);
            boolean rowsChanged = !rows.equals(vacancies);
            boolean labelsChanged = !categoryLabels.equals(state.categoryLabels());
            if (labelsChanged) categoryLabels = Map.copyOf(state.categoryLabels());
            if (filterChanged) updatePredicate();
            if (rowsChanged || labelsChanged) {
                // Пересортировать и заново отрисовать строки при изменении подписей категорий.
                rows.setAll(vacancies);
                if (labelsChanged) table.refresh();
            }
            if (rowsChanged) newCount = vacancies.stream().filter(StoredVacancy::isNew).count();
            if (rowsChanged || labelsChanged || filterChanged || columnsChanged || dataDirChanged) restoreSelection(selected);

            applyUiSettings(state.uiSettings(), state.interval());
            status.setText("Статус: " + schedulerStatus + (state.categoryLabels().isEmpty()
                    && !schedulerStatus.contains(NO_CATEGORIES) ? " | " + NO_CATEGORIES + " для опроса" : ""));
            lastUpdate.setText("Последнее обновление: " + formatDate(state.lastUpdate()));
            interval.setText("Интервал: " + UiLogic.formatInterval(state.interval()));
            nextUpdate.setText("Следующее обновление: " + formatDate(state.nextUpdate()));
            updateCounts();
        } finally {
            applyingSnapshot = false;
            updateButtons();
        }
    }

    private void applyUiSettings(UiSettings settings, Duration effectiveInterval) {
        UiSettings previous = uiSettings;
        uiSettings = settings;
        updateIntervalEditor(settings.intervalPresets(), UiLogic.intervalEditText(effectiveInterval));
        if (previous.logMaxLines() != settings.logMaxLines()) trimLog();
        boolean resizeWidth = !initialized || previous.windowWidth() != settings.windowWidth();
        boolean resizeHeight = !initialized || previous.windowHeight() != settings.windowHeight();
        initialized = true;
        if (resizeWidth || resizeHeight) applyWindowSize(resizeWidth, resizeHeight);
    }

    private void applyWindowSize(boolean resizeWidth, boolean resizeHeight) {
        if (window == null) return;
        // VisualBounds уже задан в логических координатах JavaFX; не делим размеры на DPI повторно.
        var bounds = Screen.getPrimary().getVisualBounds();
        double maximumWidth = bounds.getWidth() * 0.9;
        double maximumHeight = bounds.getHeight() * 0.9;
        window.setMinWidth(Math.min(980, maximumWidth));
        window.setMinHeight(Math.min(620, maximumHeight));
        if (resizeWidth) window.setWidth(Math.max(window.getMinWidth(), Math.min(uiSettings.windowWidth(), maximumWidth)));
        if (resizeHeight) window.setHeight(Math.max(window.getMinHeight(), Math.min(uiSettings.windowHeight(), maximumHeight)));
        if (initialized && !windowCentered) {
            window.centerOnScreen();
            windowCentered = true;
        }
    }

    private void updateIntervalEditor(List<String> presets, String effectiveText) {
        var editor = intervalBox.getEditor();
        String oldText = editor.getText();
        boolean dirty = !Objects.equals(oldText, intervalEditorBaseline);
        int anchor = editor.getAnchor();
        int caret = editor.getCaretPosition();
        if (!intervalBox.getItems().equals(presets)) intervalBox.getItems().setAll(presets);
        if (!Objects.equals(intervalBox.getValue(), effectiveText)) intervalBox.setValue(effectiveText);
        String nextText = dirty ? oldText : effectiveText;
        if (!Objects.equals(editor.getText(), nextText)) {
            editor.setText(nextText);
            if (dirty) editor.selectRange(anchor, caret);
        }
        if (!dirty) intervalEditorBaseline = effectiveText;
    }

    private void applyIntervalText(String text) {
        if (applyingSnapshot || !initialized || closed || scheduler == null) return;
        intervalEditorBaseline = text;
        runSchedulerAction("Не удалось изменить интервал опроса", current -> current.setIntervalText(text));
    }

    private void applyRunOnStart() {
        if (applyingSnapshot || !initialized || closed || scheduler == null || runOnStartPending) return;
        boolean selected = runOnStart.isSelected();
        if (selected == runOnStartFromState) return;
        runOnStartRequestAfter = snapshotSequence.get();
        runOnStartPending = true;
        try {
            scheduler.setRunOnStart(selected);
        } catch (RuntimeException exception) {
            runOnStartPending = false;
            runOnStart.setSelected(runOnStartFromState);
            logError("Не удалось изменить обновление при старте", exception);
        } finally {
            updateButtons();
        }
    }

    private void applyTheme(String requested) {
        if (closed) return;
        themeOverridden = true;
        showTheme(requested);
        themePreferences.save(requested);
    }

    private void applyPollSelection() {
        if (applyingSnapshot || closed) return;
        applyFilters();
        runSchedulerAction("Не удалось изменить настройки опроса",
                current -> current.setActiveSelection(categoryBox.getSelectedIds(), sourceBox.getSelectedIds()));
    }

    private void applyChannelSelection() {
        if (applyingSnapshot || closed) return;
        runSchedulerAction("Не удалось изменить каналы уведомлений",
                current -> current.setActiveChannels(channelBox.getSelectedIds()));
    }

    private void applyFilters() {
        if (closed) return;
        Selection selection = captureSelection();
        applyingSnapshot = true;
        try {
            updatePredicate();
            restoreSelection(selection);
            updateCounts();
        } finally {
            applyingSnapshot = false;
            updateButtons();
        }
    }

    private void updatePredicate() {
        boolean newOnly = onlyNew.isSelected();
        Set<String> categories = Set.copyOf(categoryBox.getSelectedIds());
        Set<String> sources = Set.copyOf(sourceBox.getSelectedIds());
        Set<String> levels = levelFilter;
        Set<String> companies = companyFilter;
        filteredRows.setPredicate(row -> UiLogic.matches(row, newOnly, categories, sources, levels, companies));
    }

    private Selection captureSelection() {
        var model = table.getSelectionModel();
        Set<String> keys = new HashSet<>();
        model.getSelectedItems().forEach(row -> keys.add(row.vacancy().key()));
        var focus = table.getFocusModel();
        String focusedKey = model.isSelected(focus.getFocusedIndex()) ? focus.getFocusedItem().vacancy().key() : null;
        return new Selection(keys, focusedKey);
    }

    private void restoreSelection(Selection selection) {
        var model = table.getSelectionModel();
        model.clearSelection();
        int focusedIndex = -1;
        for (int i = 0; !selection.keys().isEmpty() && i < sortedRows.size(); i++) {
            String key = sortedRows.get(i).vacancy().key();
            if (selection.keys().contains(key)) model.select(i);
            if (Objects.equals(selection.focusedKey(), key)) focusedIndex = i;
        }
        if (focusedIndex >= 0) table.getFocusModel().focus(focusedIndex);
    }

    private void openVacancy(StoredVacancy row) {
        if (closed || row == null) return;
        try {
            String url = row.vacancy().url();
            if (url == null || url.isBlank()) throw new IllegalArgumentException("ссылка отсутствует");
            URI uri = URI.create(url);
            if (uri.getHost() == null || !("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))) {
                throw new IllegalArgumentException("ожидается ссылка HTTP или HTTPS");
            }
            openUrl.accept(uri.toString());
        } catch (RuntimeException exception) {
            logError("Не удалось открыть вакансию", exception);
        }
    }

    private void openPath(String executable, Path path, String message) {
        if (closed || path == null) return;
        try {
            desktopExecutor.execute(() -> {
                try {
                    new ProcessBuilder(executable, path.toAbsolutePath().toString()).start();
                } catch (IOException | RuntimeException exception) {
                    logError(message, exception);
                }
            });
        } catch (RejectedExecutionException exception) {
            if (!closed) logError(message, exception);
        }
    }

    private void runSchedulerAction(String message, Consumer<PollScheduler> action) {
        if (closed || scheduler == null) return;
        try {
            action.accept(scheduler);
        } catch (RuntimeException exception) {
            logError(message, exception);
        }
    }

    private void logError(String message, Exception exception) {
        appendLog(formatDate(Instant.now()) + " " + message + ": "
                + Objects.requireNonNullElse(exception.getMessage(), exception.getClass().getSimpleName()));
    }

    private void appendLogOnFx(String line) {
        String text = line.replace("\r\n", "\n").replace('\r', '\n');
        log.appendText(text.endsWith("\n") ? text : text + "\n");
        trimLog();
        log.positionCaret(log.getLength());
    }

    private void trimLog() {
        var paragraphs = log.getParagraphs();
        int excess = paragraphs.size() - 1 - uiSettings.logMaxLines();
        int offset = 0;
        for (int i = 0; i < excess; i++) offset += paragraphs.get(i).length() + 1;
        if (offset > 0) log.deleteText(0, offset);
    }

    private void updateCounts() {
        counts.setText("Всего: " + rows.size() + " | Новые: " + newCount + " | Показано: " + sortedRows.size());
        emptyState.setText(rows.isEmpty() ? "Вакансий пока нет" : "Нет вакансий по выбранным фильтрам");
    }

    private void updatePathActions() {
        openConfig.setDisable(!Files.isRegularFile(configPath));
        openData.setDisable(dataDir == null || !Files.isDirectory(dataDir));
    }

    private void updateButtons() {
        var poll = UiLogic.pollButton(running, scheduler != null);
        refresh.setText(poll.label());
        refreshTooltip.setText(poll.tooltip());
        refresh.setDisable(!poll.enabled());
        var action = UiLogic.markAction(table.getSelectionModel().getSelectedItems());
        markSelection.setText(action.viewed() ? MARK_VIEWED : MARK_UNVIEWED);
        markSelection.setDisable(scheduler == null || dataDir == null || running || action.keys().isEmpty());
        runOnStart.setDisable(scheduler == null || !initialized || runOnStartPending);
        boolean categoriesEmpty = categoryBox.getItems().isEmpty();
        categoryBox.setDisable(scheduler == null || !initialized || categoriesEmpty);
        categoryTooltip.setText(categoriesEmpty ? NO_CATEGORIES + " — добавьте categories в config.local.yaml"
                : "Показывать и опрашивать только отмеченные категории: " + categoryBox.getText());
        sourceBox.setDisable(scheduler == null || !initialized || sourceBox.getItems().isEmpty());
        channelBox.setDisable(scheduler == null || !initialized || channelBox.getItems().isEmpty());
        intervalBox.setDisable(scheduler == null || !initialized);
    }

    private static String formatDate(Instant instant) {
        return instant == null ? "—" : DATE_TIME.format(instant);
    }

    private static void onFx(Runnable action) {
        if (Platform.isFxApplicationThread()) action.run();
        else Platform.runLater(action);
    }

    private record Selection(Set<String> keys, String focusedKey) { }
}
