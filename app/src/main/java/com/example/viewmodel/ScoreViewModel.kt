package com.example.viewmodel

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.AppDatabase
import com.example.data.CategoryEntity
import com.example.data.CustomSymbolEntity
import com.example.data.FolderEntity
import com.example.data.HelpTopicEntity
import com.example.data.NoteDefinitionEntity
import com.example.data.ScoreRepository
import com.example.editor.UndoRedoManager
import com.example.io.ImportResult
import com.example.io.ScoreExporter
import com.example.io.ScoreImporter
import com.example.model.PaperSize
import com.example.model.ScorePage
import com.example.model.ScoreProject
import com.example.model.ScoreSymbol
import com.example.model.StaffMeter
import com.example.model.StaffSnapper
import com.example.model.StaffSystem
import com.example.model.SymbolCategory
import com.example.model.SymbolType
import com.example.model.nearestStaff
import com.example.model.noteLength
import com.example.model.staffRhythm
import com.example.model.withRhythmPositions
import com.example.model.withStaffMeter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

sealed class EditorScreen {
    object ProjectsList : EditorScreen()
    object ScoreEditor : EditorScreen()
    object PageManager : EditorScreen()
    object PageSettings : EditorScreen()
    object ExportDialog : EditorScreen()
    object ImportDialog : EditorScreen()
    object CustomSymbolsManager : EditorScreen()
}

data class EditorUiState(
    val currentScreen: EditorScreen = EditorScreen.ProjectsList,
    val currentProject: ScoreProject? = null,
    val projectsList: List<ScoreProject> = emptyList(),
    val foldersList: List<FolderEntity> = emptyList(),
    val categoriesList: List<CategoryEntity> = emptyList(),
    val noteDefinitionsList: List<NoteDefinitionEntity> = emptyList(),
    val customSymbolsList: List<CustomSymbolEntity> = emptyList(),
    val selectedSymbolIds: Set<String> = emptySet(),
    val activePaletteSymbol: SymbolType? = SymbolType.NOTE_QUARTER,
    val activeCustomSymbol: CustomSymbolEntity? = null,
    val activePaletteCategoryId: String = "NOTES",
    val activePaletteCategory: SymbolCategory = SymbolCategory.NOTES,
    val isSnapMode: Boolean = true,
    val isMultiSelectMode: Boolean = false,
    val showGuides: Boolean = true,
    val highlightLine4: Boolean = true,
    val zoomScale: Float = 1.0f,
    val panOffsetX: Float = 0f,
    val panOffsetY: Float = 0f,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val notificationMessage: String? = null,
    val referenceImageUri: String? = null,
    val showReferenceBackdrop: Boolean = false,
    val isSaving: Boolean = false,
    val line4GuideText: String = "۴ (حلقه‌ها)",
    val line3GuideText: String = "۳ (بَک)",
    val line2GuideText: String = "۲ (میانه)",
    val line1GuideText: String = "۱ (تُم)",
    val helpTopicsList: List<HelpTopicEntity> = emptyList(),
    val rhythmStaffIndex: Int = 0,
    val simultaneousAnchorId: String? = null,
    val pendingMeterStaff: Int? = null
)

class ScoreViewModel(application: Application) : AndroidViewModel(application) {

    private val repository: ScoreRepository
    private val undoManager = UndoRedoManager()
    private val autoSaveChannel = Channel<ScoreProject>(Channel.CONFLATED)

    private val _uiState = MutableStateFlow(EditorUiState())
    val uiState: StateFlow<EditorUiState> = _uiState.asStateFlow()

    init {
        val db = AppDatabase.getInstance(application)
        repository = ScoreRepository(db.projectDao(), application)

        val prefs = application.getSharedPreferences("score_app_prefs", Context.MODE_PRIVATE)
        val savedLine4 = prefs.getString("staff_guide_line4", "۴ (حلقه‌ها)") ?: "۴ (حلقه‌ها)"
        val savedLine3 = prefs.getString("staff_guide_line3", "۳ (بَک)") ?: "۳ (بَک)"
        val savedLine2 = prefs.getString("staff_guide_line2", "۲ (میانه)") ?: "۲ (میانه)"
        val savedLine1 = prefs.getString("staff_guide_line1", "۱ (تُم)") ?: "۱ (تُم)"
        _uiState.update {
            it.copy(
                line4GuideText = savedLine4,
                line3GuideText = savedLine3,
                line2GuideText = savedLine2,
                line1GuideText = savedLine1
            )
        }

        viewModelScope.launch {
            repository.ensureDefaultCategories()
            repository.ensureDefaultNoteDefinitions()
            repository.ensureDefaultHelpTopics()
        }

        viewModelScope.launch(Dispatchers.IO) {
            autoSaveChannel.receiveAsFlow()
                .debounce(500L)
                .collectLatest { projectToSave ->
                    repository.saveProject(projectToSave)
                }
        }

        val hasSeeded = prefs.getBoolean("has_seeded_starter", false)

        viewModelScope.launch {
            repository.allProjects.collectLatest { list ->
                if (list.isEmpty() && !hasSeeded) {
                    prefs.edit().putBoolean("has_seeded_starter", true).apply()
                    val sample = repository.createDefaultStarterProject()
                    repository.saveProject(sample)
                } else {
                    _uiState.update { it.copy(projectsList = list) }
                }
            }
        }

        viewModelScope.launch {
            repository.allFolders.collectLatest { folders ->
                _uiState.update { it.copy(foldersList = folders) }
            }
        }

        viewModelScope.launch {
            repository.allCategories.collectLatest { cats ->
                _uiState.update { it.copy(categoriesList = cats) }
            }
        }

        viewModelScope.launch {
            repository.allNoteDefinitions.collectLatest { defs ->
                _uiState.update { it.copy(noteDefinitionsList = defs) }
            }
        }

        viewModelScope.launch {
            repository.allCustomSymbols.collectLatest { custom ->
                _uiState.update { it.copy(customSymbolsList = custom) }
            }
        }

        viewModelScope.launch {
            repository.allHelpTopics.collectLatest { topics ->
                _uiState.update { it.copy(helpTopicsList = topics) }
            }
        }
    }

    // --- NAVIGATION ---

    fun navigateTo(screen: EditorScreen) {
        _uiState.update { it.copy(currentScreen = screen) }
    }

    fun openProject(project: ScoreProject) {
        undoManager.clear()
        val customMap = _uiState.value.customSymbolsList.associateBy { it.id }
        var hasResynced = false
        val syncedPages = project.pages.map { page ->
            val syncedSymbols = page.symbols.map { sym ->
                if (sym.type == SymbolType.CUSTOM_SYMBOL && sym.customData != null) {
                    val matchingCustom = customMap[sym.customData]
                    if (matchingCustom != null && !matchingCustom.imagePath.isNullOrBlank()) {
                        val currentFile = sym.imagePath?.let { java.io.File(it) }
                        if (currentFile == null || !currentFile.exists() || sym.imagePath != matchingCustom.imagePath) {
                            hasResynced = true
                            sym.copy(imagePath = matchingCustom.imagePath, name = matchingCustom.name, isRingSound = matchingCustom.isRingSound)
                        } else {
                            sym
                        }
                    } else {
                        sym
                    }
                } else {
                    sym
                }
            }
            page.copy(symbols = syncedSymbols)
        }
        val targetProject = if (hasResynced) project.copy(pages = syncedPages) else project

        _uiState.update {
            it.copy(
                currentProject = targetProject,
                currentScreen = EditorScreen.ScoreEditor,
                selectedSymbolIds = emptySet(),
                rhythmStaffIndex = 0,
                simultaneousAnchorId = null,
                pendingMeterStaff = null,
                canUndo = false,
                canRedo = false,
                zoomScale = 1.0f,
                panOffsetX = 0f,
                panOffsetY = 0f
            )
        }
        if (hasResynced) {
            viewModelScope.launch { repository.saveProject(targetProject) }
        }
    }

    fun closeCurrentProject() {
        flushAutoSave()
        _uiState.update {
            it.copy(
                currentProject = null,
                currentScreen = EditorScreen.ProjectsList,
                selectedSymbolIds = emptySet()
            )
        }
    }

    fun createNewProject(title: String = "قطعه جدید") {
        val firstPage = ScorePage(title = title)
        val newProj = ScoreProject(
            title = title,
            pages = listOf(firstPage.copy(staffMeters = List(firstPage.stavesCount) { StaffMeter.DEFAULT.toString() }))
        )
        viewModelScope.launch {
            repository.saveProject(newProj)
            openProject(newProj)
        }
    }

    fun duplicateProject(project: ScoreProject) {
        val copy = project.copy(
            id = java.util.UUID.randomUUID().toString(),
            title = "${project.title} (کپی)",
            createdAt = System.currentTimeMillis(),
            updatedAt = System.currentTimeMillis()
        )
        viewModelScope.launch {
            repository.saveProject(copy)
            showNotification("پروژه با موفقیت کپی شد")
        }
    }

    fun deleteProject(project: ScoreProject) {
        viewModelScope.launch {
            repository.deleteProject(project)
            if (_uiState.value.currentProject?.id == project.id) {
                _uiState.update { it.copy(currentProject = null, currentScreen = EditorScreen.ProjectsList) }
            }
            showNotification("پروژه حذف شد")
        }
    }

    // --- SELECTION & MODES ---

    fun selectPaletteSymbol(type: SymbolType) {
        _uiState.update { current ->
            if (current.activePaletteSymbol == type && current.activeCustomSymbol == null) {
                // Tapping active symbol again cancels the selection
                current.copy(activePaletteSymbol = null, activeCustomSymbol = null)
            } else {
                current.copy(
                    activePaletteSymbol = type,
                    activeCustomSymbol = null
                )
            }
        }
    }

    fun selectCustomSymbol(custom: CustomSymbolEntity) {
        _uiState.update { current ->
            if (current.activeCustomSymbol?.id == custom.id) {
                // Tapping active custom symbol again cancels selection
                current.copy(activeCustomSymbol = null, activePaletteSymbol = null)
            } else {
                current.copy(
                    activeCustomSymbol = custom,
                    activePaletteSymbol = null
                )
            }
        }
    }

    fun cancelPaletteSelection() {
        _uiState.update { it.copy(activePaletteSymbol = null, activeCustomSymbol = null) }
    }

    fun selectCategory(categoryId: String) {
        val catEnum = try {
            SymbolCategory.valueOf(categoryId)
        } catch (e: Exception) {
            SymbolCategory.CUSTOM
        }
        _uiState.update {
            it.copy(
                activePaletteCategoryId = categoryId,
                activePaletteCategory = catEnum
            )
        }
    }

    fun selectCategory(category: SymbolCategory) {
        selectCategory(category.name)
    }

    fun toggleSnapMode() {
        _uiState.update { it.copy(isSnapMode = !it.isSnapMode) }
    }

    fun toggleMultiSelectMode() {
        _uiState.update { it.copy(isMultiSelectMode = !it.isMultiSelectMode) }
    }

    fun toggleGuides() {
        _uiState.update { it.copy(showGuides = !it.showGuides) }
    }

    fun toggleLine4Highlight() {
        _uiState.update { it.copy(highlightLine4 = !it.highlightLine4) }
    }

    fun setZoomAndPan(zoom: Float, panX: Float, panY: Float) {
        _uiState.update {
            it.copy(
                zoomScale = zoom.coerceIn(com.example.editor.ScoreTransformMath.MIN_ZOOM, com.example.editor.ScoreTransformMath.MAX_ZOOM),
                panOffsetX = panX,
                panOffsetY = panY
            )
        }
    }

    fun resetZoom() {
        _uiState.update { it.copy(zoomScale = 1.0f, panOffsetX = 0f, panOffsetY = 0f) }
    }

    // --- CANVAS TAP & SYMBOL INTERACTION ---

    /**
     * Called when the user taps on the score sheet.
     * Can select an existing symbol or place the currently active palette symbol.
     */
    fun onCanvasTap(logicalX: Float, logicalY: Float) {
        val project = _uiState.value.currentProject ?: return
        val page = project.activePage
        val state = _uiState.value
        val staff = page.nearestStaff(logicalY)
        val anchor = page.symbols.find { it.id == state.simultaneousAnchorId }
        if (anchor != null) {
            addSimultaneousStroke(page, staff, logicalY, anchor)
            return
        }
        if (staff != null) {
            _uiState.update { it.copy(rhythmStaffIndex = staff.index) }
        }
        val activeType = state.activePaletteSymbol
        if (staff != null && page.staffRhythm(staff.index) != null &&
            activeType != null && activeType.defaultCategory == SymbolCategory.TIME_SIGNATURES
        ) {
            placeSymbolAt(logicalX, logicalY, activeType)
            return
        }

        // Check if user tapped an existing symbol (taking rotation and zoom into account)
        val hitSymbol = com.example.editor.ScoreTransformMath.findHitSymbol(
            logicalX = logicalX,
            logicalY = logicalY,
            symbols = page.symbols,
            lineSpacing = page.lineSpacing,
            zoomScale = _uiState.value.zoomScale,
            selectedSymbolIds = _uiState.value.selectedSymbolIds
        )


        if (hitSymbol != null) {
            if (_uiState.value.isMultiSelectMode) {
                // Toggle selection
                val current = _uiState.value.selectedSymbolIds.toMutableSet()
                if (current.contains(hitSymbol.id)) {
                    current.remove(hitSymbol.id)
                } else {
                    current.add(hitSymbol.id)
                }
                _uiState.update { it.copy(selectedSymbolIds = current) }
            } else {
                _uiState.update { it.copy(selectedSymbolIds = setOf(hitSymbol.id)) }
            }
            return
        }

        // Tapped empty space
        if (_uiState.value.selectedSymbolIds.isNotEmpty() &&
            _uiState.value.activePaletteSymbol == null &&
            _uiState.value.activeCustomSymbol == null
        ) {
            // Deselect
            _uiState.update { it.copy(selectedSymbolIds = emptySet()) }
            return
        }

        // Place new custom symbol if active
        val customSymbol = _uiState.value.activeCustomSymbol
        if (customSymbol != null) {
            placeCustomSymbolAt(logicalX, logicalY, customSymbol)
            return
        }

        // Place new symbol from active palette
        val paletteSymbol = _uiState.value.activePaletteSymbol ?: return
        placeSymbolAt(logicalX, logicalY, paletteSymbol)
    }

    fun placeCustomSymbolAt(rawX: Float, rawY: Float, custom: CustomSymbolEntity) {
        val project = _uiState.value.currentProject ?: return
        val page = project.activePage
        val staves = page.generateStaves()
        val isRingSound = custom.isRingSound

        // Strict line 4 constraint for ring sounds!
        val (finalX, finalY) = StaffSnapper.calculatePosition(
            candidateX = rawX,
            candidateY = rawY,
            isRingSound = isRingSound,
            isSnapMode = _uiState.value.isSnapMode,
            staves = staves
        )

        val newSymbol = ScoreSymbol(
            type = SymbolType.CUSTOM_SYMBOL,
            category = SymbolCategory.CUSTOM,
            name = custom.name,
            x = finalX,
            y = finalY,
            isRingSound = isRingSound,
            imagePath = custom.imagePath,
            customData = custom.id,
            durationValue = custom.durationValue
        )
        insertSymbol(page, page.nearestStaff(rawY), newSymbol)
    }

    fun placeSymbolAt(rawX: Float, rawY: Float, type: SymbolType) {
        val project = _uiState.value.currentProject ?: return
        val page = project.activePage
        val staves = page.generateStaves()
        val staff = page.nearestStaff(rawY)
        if (staff != null && type.defaultCategory == SymbolCategory.TIME_SIGNATURES &&
            page.staffRhythm(staff.index) != null
        ) {
            val meter = StaffMeter.fromSymbol(type)
            if (meter != null) {
                if (!setStaffMeter(staff.index, meter.toString())) {
                    showNotification("نت‌های این ردیف در میزان‌نمای انتخاب‌شده جا نمی‌شوند")
                }
            }
            else _uiState.update { it.copy(pendingMeterStaff = staff.index) }
            return
        }
        val isRingSound = type.isRingSound || type.defaultCategory == SymbolCategory.RING_SOUNDS

        // Strict line 4 constraint for ring sounds!
        val (finalX, finalY) = StaffSnapper.calculatePosition(
            candidateX = rawX,
            candidateY = rawY,
            isRingSound = isRingSound,
            isSnapMode = _uiState.value.isSnapMode,
            staves = staves
        )

        val newSymbol = ScoreSymbol(
            type = type,
            category = type.defaultCategory,
            name = type.defaultTitleFa,
            x = finalX,
            y = finalY,
            isRingSound = isRingSound
        )

        insertSymbol(page, staff, newSymbol)
    }

    private fun insertSymbol(page: ScorePage, staff: StaffSystem?, symbol: ScoreSymbol) {
        val rhythm = staff?.let { page.staffRhythm(it.index) }
        val duration = symbol.noteLength()
        val placed = if (staff != null && rhythm != null && duration != null) {
            if (duration > rhythm.remaining) {
                showNotification("این نت یا سکوت جا نمی‌شود. کشش باقی‌مانده: ${rhythm.remaining} از نت گرد")
                return
            }
            symbol.copy(
                durationValue = duration.toString(),
                rhythmStaff = staff.index,
                rhythmMeasure = rhythm.entryMeasure,
                rhythmGroup = symbol.id
            )
        } else {
            symbol
        }
        updateActivePageSymbols(page.symbols + placed)
        _uiState.update {
            it.copy(selectedSymbolIds = setOf(placed.id), rhythmStaffIndex = staff?.index ?: it.rhythmStaffIndex)
        }
    }

    fun beginSimultaneousStroke() {
        val state = _uiState.value
        val note = state.currentProject?.activePage?.symbols?.singleOrNull {
            it.id in state.selectedSymbolIds && it.rhythmGroup != null && it.category != SymbolCategory.RESTS
        } ?: return
        if (state.selectedSymbolIds.size != 1) return
        _uiState.update { it.copy(simultaneousAnchorId = note.id, rhythmStaffIndex = note.rhythmStaff ?: 0) }
    }

    fun insertAtRhythmCursor() {
        val state = _uiState.value
        val page = state.currentProject?.activePage ?: return
        val staff = page.generateStaves().getOrNull(state.rhythmStaffIndex) ?: return
        val rhythm = page.staffRhythm(staff.index) ?: return
        val x = rhythm.layout(staff).cursorX
        val y = page.symbols.lastOrNull { it.rhythmStaff == staff.index }?.y ?: staff.line1Y
        val custom = state.activeCustomSymbol
        val type = state.activePaletteSymbol
        when {
            custom?.durationValue != null -> placeCustomSymbolAt(x, y, custom)
            type != null && (type.defaultCategory == SymbolCategory.NOTES ||
                type.defaultCategory == SymbolCategory.RESTS) ->
                placeSymbolAt(x, y, type)
            else -> showNotification("ابتدا یک نت یا سکوت با کشش مشخص انتخاب کنید")
        }
    }

    fun cancelSimultaneousStroke() {
        _uiState.update { it.copy(simultaneousAnchorId = null) }
    }

    private fun addSimultaneousStroke(page: ScorePage, staff: StaffSystem?, y: Float, anchor: ScoreSymbol) {
        if (staff == null || staff.index != anchor.rhythmStaff) {
            showNotification("ضربهٔ هم‌زمان را روی همان ردیف چهارخطی بگذارید")
            return
        }
        val custom = _uiState.value.activeCustomSymbol
        val isRing = custom?.isRingSound ?: anchor.isRingSound
        val targetY = StaffSnapper.calculatePosition(
            anchor.x, y, isRing, _uiState.value.isSnapMode, listOf(staff)
        ).second
        if (page.symbols.any { it.rhythmGroup == anchor.rhythmGroup && kotlin.math.abs(it.y - targetY) < 0.1f }) {
            showNotification("این جایگاه از قبل یک ضربهٔ هم‌زمان دارد")
            return
        }
        val newId = java.util.UUID.randomUUID().toString()
        val stroke = if (custom == null) {
            anchor.copy(id = newId, y = targetY)
        } else {
            anchor.copy(
                id = newId,
                type = SymbolType.CUSTOM_SYMBOL,
                category = SymbolCategory.CUSTOM,
                name = custom.name,
                y = targetY,
                isRingSound = isRing,
                imagePath = custom.imagePath,
                customData = custom.id
            )
        }
        updateActivePageSymbols(page.symbols + stroke)
        _uiState.update { it.copy(selectedSymbolIds = setOf(stroke.id), simultaneousAnchorId = null) }
    }

    fun setStaffMeter(index: Int, value: String): Boolean {
        val meter = StaffMeter.parse(value) ?: return false
        val project = _uiState.value.currentProject ?: return false
        val page = project.activePage.withStaffMeter(index, meter) ?: return false
        if (page != project.activePage) {
            undoManager.clear()
            updateProject(project.updateActivePage { page })
            _uiState.update {
                it.copy(canUndo = false, canRedo = false, selectedSymbolIds = emptySet(), simultaneousAnchorId = null)
            }
        }
        _uiState.update { it.copy(rhythmStaffIndex = index, pendingMeterStaff = null) }
        return true
    }

    fun clearPendingMeterStaff() {
        _uiState.update { it.copy(pendingMeterStaff = null) }
    }

    // --- SYMBOL MANIPULATION (DRAG, RESIZE, FLIP STEM, DELETE, DUPLICATE) ---

    // Tracks initial positions of dragged symbols to calculate snapping from the original baseline
    // rather than accumulating rounding errors on each frame
    private var dragInitialPositions: Map<String, Pair<Float, Float>>? = null
    private var accumulatedDragDeltaX: Float = 0f
    private var accumulatedDragDeltaY: Float = 0f

    fun selectSymbolForDrag(symbolId: String) {
        val currentSelected = _uiState.value.selectedSymbolIds
        if (!currentSelected.contains(symbolId)) {
            _uiState.update { it.copy(selectedSymbolIds = setOf(symbolId)) }
        }
    }

    fun onSymbolDragStarted(specificSymbolId: String? = null) {
        val project = _uiState.value.currentProject ?: return
        recordUndo(project.activePage.symbols)
        val selectedIds = if (specificSymbolId != null && !_uiState.value.selectedSymbolIds.contains(specificSymbolId)) {
            val newSet = setOf(specificSymbolId)
            _uiState.update { it.copy(selectedSymbolIds = newSet) }
            newSet
        } else {
            _uiState.value.selectedSymbolIds
        }
        dragInitialPositions = project.activePage.symbols
            .filter { selectedIds.contains(it.id) }
            .associate { it.id to (it.x to it.y) }
        accumulatedDragDeltaX = 0f
        accumulatedDragDeltaY = 0f
    }

    fun onSymbolDrag(deltaX: Float, deltaY: Float) {
        val project = _uiState.value.currentProject ?: return
        val selectedIds = _uiState.value.selectedSymbolIds
        if (selectedIds.isEmpty()) return

        val initialPositions = dragInitialPositions ?: run {
            val map = project.activePage.symbols
                .filter { selectedIds.contains(it.id) }
                .associate { it.id to (it.x to it.y) }
            dragInitialPositions = map
            map
        }
        if (initialPositions.isEmpty()) return

        accumulatedDragDeltaX += deltaX
        accumulatedDragDeltaY += deltaY

        val page = project.activePage
        val staves = page.generateStaves()

        val updatedSymbols = page.symbols.map { sym ->
            val initPos = initialPositions[sym.id]
            if (initPos != null) {
                val candidateX = initPos.first + accumulatedDragDeltaX
                val candidateY = initPos.second + accumulatedDragDeltaY

                val rhythmStaff = sym.rhythmStaff?.let { staves.getOrNull(it) }
                if (rhythmStaff != null) {
                    val (_, y) = StaffSnapper.calculatePosition(
                        sym.x,
                        candidateY.coerceIn(rhythmStaff.topY, rhythmStaff.bottomY),
                        sym.isRingSound, _uiState.value.isSnapMode, listOf(rhythmStaff)
                    )
                    sym.copy(y = y)
                } else if (sym.type == SymbolType.TEXT_ANNOTATION) {
                    sym.copy(x = candidateX, y = candidateY)
                } else {
                    val (fx, fy) = StaffSnapper.calculatePosition(
                        candidateX = candidateX,
                        candidateY = candidateY,
                        isRingSound = sym.isRingSound,
                        isSnapMode = _uiState.value.isSnapMode,
                        staves = staves
                    )
                    sym.copy(x = fx, y = fy)
                }
            } else {
                sym
            }
        }

        updateActivePageSymbols(updatedSymbols, recordHistory = false)
    }

    fun onSymbolDragFinished() {
        dragInitialPositions = null
        accumulatedDragDeltaX = 0f
        accumulatedDragDeltaY = 0f
        triggerAutoSave()
    }

    fun resizeSelected(scaleMultiplier: Float) {
        val project = _uiState.value.currentProject ?: return
        val selectedIds = _uiState.value.selectedSymbolIds
        if (selectedIds.isEmpty()) return

        val page = project.activePage

        val updated = page.symbols.map { sym ->
            if (selectedIds.contains(sym.id)) {
                val newScale = (sym.scale * scaleMultiplier).coerceIn(0.5f, 2.5f)
                sym.copy(scale = newScale)
            } else sym
        }
        updateActivePageSymbols(updated)
    }

    fun flipStemSelected() {
        val project = _uiState.value.currentProject ?: return
        val selectedIds = _uiState.value.selectedSymbolIds
        if (selectedIds.isEmpty()) return

        val page = project.activePage

        val updated = page.symbols.map { sym ->
            if (selectedIds.contains(sym.id)) {
                sym.copy(isStemUp = !sym.isStemUp)
            } else sym
        }
        updateActivePageSymbols(updated)
    }

    /**
     * Moves selected symbols vertically in increments of half staff line spacing (occupying lines & spaces).
     * Y decreases when moving UP and increases when moving DOWN.
     * Preserves relative positions across multi-selection and enforces line 4 for ring sounds.
     */
    fun moveSelectedSymbolsVertical(directionUp: Boolean) {
        val project = _uiState.value.currentProject ?: return
        val selectedIds = _uiState.value.selectedSymbolIds
        if (selectedIds.isEmpty()) {
            showNotification("ابتدا نماد مورد نظر را انتخاب کنید")
            return
        }

        val page = project.activePage
        val staves = page.generateStaves()
        // Configurable step based on staff line spacing
        val step = page.lineSpacing * 0.5f
        val deltaY = if (directionUp) -step else step

        val updatedSymbols = page.symbols.map { sym ->
            if (selectedIds.contains(sym.id)) {
                val rhythmStaff = sym.rhythmStaff?.let { staves.getOrNull(it) }
                if (rhythmStaff != null) {
                    val y = if (sym.isRingSound) rhythmStaff.line4Y
                    else (sym.y + deltaY).coerceIn(rhythmStaff.topY, rhythmStaff.bottomY)
                    sym.copy(y = y)
                } else if (sym.isRingSound) {
                    val (fx, fy) = StaffSnapper.calculatePosition(
                        candidateX = sym.x,
                        candidateY = sym.y + deltaY,
                        isRingSound = true,
                        isSnapMode = false,
                        staves = staves
                    )
                    sym.copy(y = fy)
                } else {
                    val candidateY = sym.y + deltaY
                    val nearestStaff = staves.minByOrNull {
                        val centerY = (it.line1Y + it.line4Y) / 2f
                        Math.abs(centerY - candidateY)
                    }
                    val clampedY = if (nearestStaff != null) {
                        candidateY.coerceIn(nearestStaff.line4Y - page.lineSpacing * 3f, nearestStaff.line1Y + page.lineSpacing * 3f)
                    } else candidateY
                    sym.copy(y = clampedY)
                }
            } else {
                sym
            }
        }

        updateActivePageSymbols(updatedSymbols)
        triggerAutoSave()
    }

    /**
     * Rotates selected symbols by exactly 30 degrees clockwise.
     * 12 steps complete a full 360-degree rotation (0, 30, 60, ..., 330, 0).
     */
    fun rotateSelected() {
        val project = _uiState.value.currentProject ?: return
        val selectedIds = _uiState.value.selectedSymbolIds
        if (selectedIds.isEmpty()) {
            showNotification("ابتدا نماد مورد نظر را انتخاب کنید")
            return
        }

        val page = project.activePage

        val updatedSymbols = page.symbols.map { sym ->
            if (selectedIds.contains(sym.id)) {
                val nextRot = ((sym.rotation + 30f) % 360f).let { if (it < 0f) it + 360f else it }
                sym.copy(rotation = nextRot)
            } else {
                sym
            }
        }

        updateActivePageSymbols(updatedSymbols)
        triggerAutoSave()
    }


    fun duplicateSelected() {
        val project = _uiState.value.currentProject ?: return
        val selectedIds = _uiState.value.selectedSymbolIds
        if (selectedIds.isEmpty()) return

        val page = project.activePage

        val source = page.symbols.filter { it.id in selectedIds }
        val newClones = mutableListOf<ScoreSymbol>()
        for (group in source.groupBy { it.rhythmGroup ?: it.id }.values) {
            val first = group.first()
            val duration = first.noteLength()
            val rhythm = first.rhythmStaff?.let { page.copy(symbols = page.symbols + newClones).staffRhythm(it) }
            if (rhythm != null && duration != null && duration > rhythm.remaining) {
                showNotification("نمادهای انتخاب‌شده در میزان جا نمی‌شوند. کشش باقی‌مانده: ${rhythm.remaining} از نت گرد")
                return
            }
            val groupId = if (rhythm != null) java.util.UUID.randomUUID().toString() else null
            for (sym in group) {
                newClones.add(sym.copy(
                    id = java.util.UUID.randomUUID().toString(),
                    x = if (rhythm == null) sym.x + 25f else sym.x,
                    y = if (sym.isRingSound || rhythm != null) sym.y else sym.y + 10f,
                    rhythmMeasure = rhythm?.entryMeasure,
                    rhythmGroup = groupId
                ))
            }
        }

        updateActivePageSymbols(page.symbols + newClones)
        _uiState.update { it.copy(selectedSymbolIds = newClones.map { clone -> clone.id }.toSet()) }
        showNotification("نمادها تکثیر شدند")
    }

    fun deleteSelected() {
        val project = _uiState.value.currentProject ?: return
        val selectedIds = _uiState.value.selectedSymbolIds
        if (selectedIds.isEmpty()) return

        val page = project.activePage

        val remaining = page.symbols.filterNot { selectedIds.contains(it.id) }
        updateActivePageSymbols(remaining)
        _uiState.update { it.copy(selectedSymbolIds = emptySet(), simultaneousAnchorId = null) }
        showNotification("نمادهای انتخاب‌شده حذف شدند")
    }

    // --- UNDO & REDO ---

    private fun recordUndo(symbols: List<ScoreSymbol>) {
        undoManager.recordState(symbols)
        _uiState.update { it.copy(canUndo = undoManager.canUndo, canRedo = undoManager.canRedo) }
    }

    fun undo() {
        val project = _uiState.value.currentProject ?: return
        val previous = undoManager.undo(project.activePage.symbols) ?: return
        updateActivePageSymbols(previous, recordHistory = false)
        _uiState.update {
            it.copy(
                canUndo = undoManager.canUndo,
                canRedo = undoManager.canRedo,
                selectedSymbolIds = emptySet(),
                simultaneousAnchorId = null
            )
        }
        showNotification("عملیات لغو شد")
    }

    fun redo() {
        val project = _uiState.value.currentProject ?: return
        val next = undoManager.redo(project.activePage.symbols) ?: return
        updateActivePageSymbols(next, recordHistory = false)
        _uiState.update {
            it.copy(
                canUndo = undoManager.canUndo,
                canRedo = undoManager.canRedo,
                selectedSymbolIds = emptySet(),
                simultaneousAnchorId = null
            )
        }
        showNotification("عملیات مجدداً انجام شد")
    }

    // --- PAGE MANAGEMENT ---

    fun addNewPage() {
        val project = _uiState.value.currentProject ?: return
        val templatePage = project.activePage
        val lastMeter = templatePage.staffMeters.lastOrNull { it != null } ?: StaffMeter.DEFAULT.toString()
        val newPage = templatePage.copy(
            id = java.util.UUID.randomUUID().toString(),
            pageNumber = project.pages.size + 1,
            symbols = emptyList(),
            staffMeters = List(templatePage.stavesCount) { lastMeter }
        )
        val updatedProject = project.copy(
            pages = project.pages + newPage,
            activePageIndex = project.pages.size
        )
        updateProject(updatedProject)
        undoManager.clear()
        _uiState.update { it.copy(canUndo = false, canRedo = false, selectedSymbolIds = emptySet(),
            rhythmStaffIndex = 0, simultaneousAnchorId = null, pendingMeterStaff = null) }
        showNotification("صفحه جدید افزوده شد")
    }

    fun switchActivePage(index: Int) {
        val project = _uiState.value.currentProject ?: return
        if (index in project.pages.indices) {
            undoManager.clear()
            _uiState.update {
                it.copy(
                    currentProject = project.copy(activePageIndex = index),
                    selectedSymbolIds = emptySet(),
                    rhythmStaffIndex = 0,
                    simultaneousAnchorId = null,
                    pendingMeterStaff = null,
                    canUndo = false,
                    canRedo = false
                )
            }
        }
    }

    fun deleteCurrentPage() {
        val project = _uiState.value.currentProject ?: return
        if (project.pages.size <= 1) {
            showNotification("پروژه باید حداقل دارای یک صفحه باشد")
            return
        }

        val updatedPages = project.pages.toMutableList()
        val removeIndex = project.activePageIndex
        updatedPages.removeAt(removeIndex)

        // Renumber pages
        val renumbered = updatedPages.mapIndexed { idx, p -> p.copy(pageNumber = idx + 1) }
        val newIndex = (removeIndex - 1).coerceAtLeast(0)

        val updated = project.copy(pages = renumbered, activePageIndex = newIndex)
        updateProject(updated)
        undoManager.clear()
        _uiState.update { it.copy(canUndo = false, canRedo = false, selectedSymbolIds = emptySet(),
            rhythmStaffIndex = 0, simultaneousAnchorId = null, pendingMeterStaff = null) }
        showNotification("صفحه حذف شد")
    }

    fun reorderPages(fromIndex: Int, toIndex: Int) {
        val project = _uiState.value.currentProject ?: return
        if (fromIndex !in project.pages.indices || toIndex !in project.pages.indices) return

        val pages = project.pages.toMutableList()
        val item = pages.removeAt(fromIndex)
        pages.add(toIndex, item)
        val renumbered = pages.mapIndexed { idx, p -> p.copy(pageNumber = idx + 1) }

        updateProject(project.copy(pages = renumbered, activePageIndex = toIndex))
    }

    fun updatePageSettings(
        paperSize: PaperSize,
        stavesCount: Int,
        lineSpacing: Float,
        line4SpacingRatio: Float,
        title: String,
        subtitle: String,
        lessonNumber: String
    ) {
        val project = _uiState.value.currentProject ?: return
        val staffCount = stavesCount.coerceIn(1, 16)
        if (project.activePage.symbols.any { (it.rhythmStaff ?: -1) >= staffCount }) {
            showNotification("ابتدا نت‌های ردیف‌هایی را که می‌خواهید حذف کنید بردارید")
            return
        }
        val updatedProject = project.updateActivePage { current ->
            val updated = current.copy(
                paperSize = paperSize,
                stavesCount = staffCount,
                lineSpacing = lineSpacing.coerceIn(10f, 26f),
                line4SpacingRatio = line4SpacingRatio.coerceIn(0.8f, 2.0f),
                title = title,
                subtitle = subtitle,
                lessonNumber = lessonNumber,
                staffMeters = if (current.staffMeters.isEmpty()) emptyList() else List(staffCount) { index ->
                    if (index < current.staffMeters.size) current.staffMeters[index]
                    else current.staffMeters.lastOrNull { it != null }
                }
            )
            val previousStaves = current.generateStaves()
            val newStaves = updated.generateStaves()
            updated.copy(symbols = current.symbols.map { symbol ->
                val index = symbol.rhythmStaff ?: return@map symbol
                val before = previousStaves.getOrNull(index) ?: return@map symbol
                val after = newStaves.getOrNull(index) ?: return@map symbol
                val y = when {
                    symbol.isRingSound -> after.line4Y
                    symbol.y < before.line3Y -> {
                        val upperIntervalRatio = (after.line3Y - after.line4Y) / (before.line3Y - before.line4Y)
                        after.line3Y + (symbol.y - before.line3Y) * upperIntervalRatio
                    }
                    else -> after.line1Y + (symbol.y - before.line1Y) * (after.lineSpacing / before.lineSpacing)
                }.coerceIn(after.topY, after.bottomY)
                symbol.copy(y = y)
            }).withRhythmPositions()
        }
        updateProject(updatedProject)
        if (project.activePage.staffMeters.isNotEmpty()) {
            undoManager.clear()
            _uiState.update { it.copy(canUndo = false, canRedo = false,
                rhythmStaffIndex = it.rhythmStaffIndex.coerceAtMost(staffCount - 1), simultaneousAnchorId = null) }
        }
        showNotification("تنظیمات صفحه اعمال شد")
    }

    // --- PERSISTENCE & AUTO-SAVE ---

    private fun updateActivePageSymbols(symbols: List<ScoreSymbol>, recordHistory: Boolean = true) {
        val project = _uiState.value.currentProject ?: return
        if (recordHistory) {
            recordUndo(project.activePage.symbols)
        }
        val updatedProject = project.updateActivePage { it.copy(symbols = symbols).withRhythmPositions() }
        _uiState.update { it.copy(currentProject = updatedProject) }
        triggerAutoSave()
    }

    private fun updateProject(project: ScoreProject) {
        _uiState.update { it.copy(currentProject = project) }
        triggerAutoSave()
    }

    fun saveProjectExplicitly() {
        val project = _uiState.value.currentProject ?: return
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.update { it.copy(isSaving = true) }
            repository.saveProject(project)
            withContext(Dispatchers.Main) {
                _uiState.update { it.copy(isSaving = false) }
                showNotification("پروژه ذخیره شد")
            }
        }
    }

    private fun triggerAutoSave() {
        val project = _uiState.value.currentProject ?: return
        autoSaveChannel.trySend(project)
    }

    fun flushAutoSave() {
        val project = _uiState.value.currentProject ?: return
        viewModelScope.launch(Dispatchers.IO) {
            repository.saveProject(project)
        }
    }

    // --- STAFF GUIDE TEXT CUSTOMIZATION ---

    fun updateStaffGuides(line4: String, line3: String, line2: String, line1: String) {
        val prefs = getApplication<Application>().getSharedPreferences("score_app_prefs", Context.MODE_PRIVATE)
        prefs.edit()
            .putString("staff_guide_line4", line4.trim())
            .putString("staff_guide_line3", line3.trim())
            .putString("staff_guide_line2", line2.trim())
            .putString("staff_guide_line1", line1.trim())
            .apply()
        _uiState.update {
            it.copy(
                line4GuideText = line4.trim(),
                line3GuideText = line3.trim(),
                line2GuideText = line2.trim(),
                line1GuideText = line1.trim()
            )
        }
        showNotification("متن راهنمای خطوط حامل به‌روزرسانی شد")
    }

    fun resetStaffGuides() {
        val prefs = getApplication<Application>().getSharedPreferences("score_app_prefs", Context.MODE_PRIVATE)
        prefs.edit()
            .remove("staff_guide_line4")
            .remove("staff_guide_line3")
            .remove("staff_guide_line2")
            .remove("staff_guide_line1")
            .apply()
        _uiState.update {
            it.copy(
                line4GuideText = "۴ (حلقه‌ها)",
                line3GuideText = "۳ (بَک)",
                line2GuideText = "۲ (میانه)",
                line1GuideText = "۱ (تُم)"
            )
        }
        showNotification("متن راهنمای خطوط حامل به پیش‌فرض بازگردانده شد")
    }

    // --- CUSTOM SYMBOLS ---

    fun createCustomSymbolFromUri(
        context: Context,
        imageUri: Uri,
        name: String,
        categoryId: String,
        isRingSound: Boolean,
        durationValue: String? = null,
        onResult: ((Boolean, String?) -> Unit)? = null
    ) {
        viewModelScope.launch {
            val (entity, error) = repository.addCustomSymbolFromUri(context, imageUri, name, categoryId, isRingSound, durationValue)
            if (entity != null) {
                selectCustomSymbol(entity)
                val msg = "نماد سفارشی '$name' با موفقیت به کتابخانه افزوده شد"
                showNotification(msg)
                onResult?.invoke(true, null)
            } else {
                val errorMsg = error ?: "خطا در پردازش یا ذخیره‌سازی نماد سفارشی"
                showNotification(errorMsg)
                onResult?.invoke(false, errorMsg)
            }
        }
    }

    fun replaceCustomSymbolImage(
        context: Context,
        symbol: CustomSymbolEntity,
        newImageUri: Uri,
        onResult: ((Boolean, String?) -> Unit)? = null
    ) {
        viewModelScope.launch {
            val oldPath = symbol.imagePath
            val (updated, error) = repository.replaceCustomSymbolImage(context, symbol, newImageUri)
            if (updated != null) {
                if (oldPath != null) {
                    com.example.util.CustomSymbolImageHelper.evict(oldPath)
                }
                if (_uiState.value.activeCustomSymbol?.id == updated.id) {
                    _uiState.update { it.copy(activeCustomSymbol = updated) }
                }
                val proj = _uiState.value.currentProject
                if (proj != null) {
                    var modified = false
                    val updatedPages = proj.pages.map { page ->
                        val newSymbols = page.symbols.map { s ->
                            if (s.customData == updated.id || (oldPath != null && s.imagePath == oldPath)) {
                                modified = true
                                s.copy(imagePath = updated.imagePath, name = updated.name, isRingSound = updated.isRingSound)
                            } else {
                                s
                            }
                        }
                        page.copy(symbols = newSymbols)
                    }
                    if (modified) {
                        val updatedProj = proj.copy(pages = updatedPages, updatedAt = System.currentTimeMillis())
                        _uiState.update { it.copy(currentProject = updatedProj) }
                        repository.saveProject(updatedProj)
                    }
                }
                showNotification("تصویر نماد سفارشی '${updated.name}' با موفقیت تغییر یافت")
                onResult?.invoke(true, null)
            } else {
                val errorMsg = error ?: "خطا در تعویض تصویر نماد"
                showNotification(errorMsg)
                onResult?.invoke(false, errorMsg)
            }
        }
    }

    fun createCustomSymbol(
        name: String,
        categoryId: String = "CUSTOM",
        isRingSound: Boolean = false,
        vectorPath: String? = null,
        durationValue: String? = null
    ) {
        viewModelScope.launch {
            val entity = repository.addCustomSymbol(name, categoryId, isRingSound, vectorPath, durationValue)
            selectCustomSymbol(entity)
            showNotification("نماد سفارشی '$name' با موفقیت افزوده شد")
        }
    }

    fun updateCustomSymbol(symbol: CustomSymbolEntity) {
        viewModelScope.launch {
            repository.updateCustomSymbol(symbol)
            if (_uiState.value.activeCustomSymbol?.id == symbol.id) {
                _uiState.update { it.copy(activeCustomSymbol = symbol) }
            }
            val proj = _uiState.value.currentProject
            if (proj != null) {
                var modified = false
                val updatedPages = proj.pages.map { page ->
                    val newSymbols = page.symbols.map { s ->
                        if (s.customData == symbol.id) {
                            modified = true
                            s.copy(name = symbol.name, isRingSound = symbol.isRingSound, imagePath = symbol.imagePath ?: s.imagePath)
                        } else {
                            s
                        }
                    }
                    page.copy(symbols = newSymbols)
                }
                if (modified) {
                    val updatedProj = proj.copy(pages = updatedPages, updatedAt = System.currentTimeMillis())
                    _uiState.update { it.copy(currentProject = updatedProj) }
                    repository.saveProject(updatedProj)
                }
            }
            showNotification("اطلاعات نماد سفارشی '${symbol.name}' بروزرسانی شد")
        }
    }

    fun removeCustomSymbol(id: String, context: Context? = null) {
        viewModelScope.launch {
            repository.deleteCustomSymbol(id, context)
            if (_uiState.value.activeCustomSymbol?.id == id) {
                _uiState.update { it.copy(activeCustomSymbol = null) }
            }
            showNotification("نماد سفارشی حذف شد")
        }
    }

    // --- CATEGORIES & NOTE DEFINITIONS ---

    fun addCategory(titleFa: String) {
        viewModelScope.launch {
            repository.addCategory(titleFa)
            showNotification("دسته‌بندی '$titleFa' افزوده شد")
        }
    }

    fun updateCategory(category: CategoryEntity) {
        viewModelScope.launch {
            repository.updateCategory(category)
            showNotification("دسته‌بندی بروزرسانی شد")
        }
    }

    fun deleteCategorySafely(categoryId: String) {
        viewModelScope.launch {
            repository.deleteCategorySafely(categoryId)
            if (_uiState.value.activePaletteCategoryId == categoryId) {
                selectCategory("NOTES")
            }
            showNotification("دسته‌بندی با حفظ نمادها حذف شد")
        }
    }

    fun deleteCategoryWithSymbols(categoryId: String) {
        viewModelScope.launch {
            repository.deleteCategoryWithSymbols(categoryId)
            if (_uiState.value.activePaletteCategoryId == categoryId) {
                selectCategory("NOTES")
            }
            showNotification("دسته‌بندی و تمام نمادهای آن حذف شدند")
        }
    }

    fun deleteCategoryAndMoveSymbols(categoryId: String, targetCategoryId: String) {
        viewModelScope.launch {
            repository.deleteCategoryAndMoveSymbols(categoryId, targetCategoryId)
            if (_uiState.value.activePaletteCategoryId == categoryId) {
                selectCategory(targetCategoryId)
            }
            showNotification("دسته‌بندی حذف و نمادها منتقل شدند")
        }
    }

    fun importBulkSymbols(
        context: Context,
        itemsToImport: List<com.example.io.BulkImportItem>,
        renameDuplicates: Boolean,
        onDone: (Int) -> Unit = {}
    ) {
        viewModelScope.launch {
            val count = com.example.io.BulkSymbolImporter.executeImport(
                context = context,
                itemsToImport = itemsToImport,
                renameDuplicates = renameDuplicates
            ) { entity ->
                repository.insertCustomSymbol(entity)
            }
            showNotification("$count نماد با موفقیت درون‌ریزی شد")
            onDone(count)
        }
    }

    fun addNoteDefinition(
        name: String,
        symbolType: SymbolType,
        categoryId: String,
        duration: String,
        isRingSound: Boolean
    ) {
        viewModelScope.launch {
            repository.addNoteDefinition(
                name = name,
                symbolType = symbolType,
                categoryId = categoryId,
                duration = duration,
                isRingSound = isRingSound,
                imagePath = null
            )
            showNotification("تعریف نت '$name' افزوده شد")
        }
    }

    fun updateNoteDefinition(def: NoteDefinitionEntity) {
        viewModelScope.launch {
            repository.updateNoteDefinition(def)
            showNotification("تعریف نت '${def.name}' بروزرسانی شد")
        }
    }

    fun deleteNoteDefinition(id: String) {
        viewModelScope.launch {
            val def = _uiState.value.noteDefinitionsList.find { it.id == id }
            repository.deleteNoteDefinition(id)
            if (def != null && _uiState.value.activePaletteSymbol?.name == def.symbolTypeName) {
                _uiState.update { it.copy(activePaletteSymbol = null) }
            }
            showNotification("تعریف نت حذف شد")
        }
    }

    fun toggleNoteDefinitionHidden(id: String, hidden: Boolean) {
        viewModelScope.launch {
            repository.hideNoteDefinition(id, hidden)
        }
    }

    fun toggleCustomSymbolHidden(id: String, hidden: Boolean) {
        viewModelScope.launch {
            repository.hideCustomSymbol(id, hidden)
        }
    }

    // --- TEXT ANNOTATIONS ---

    fun addTextAnnotation(
        text: String,
        fontSizeSp: Float = 14f,
        isBold: Boolean = false,
        isItalic: Boolean = false,
        alignment: String = "right",
        colorHex: String = "#1C1A18",
        candidateX: Float? = null,
        candidateY: Float? = null
    ) {
        val project = _uiState.value.currentProject ?: return
        val page = project.activePage

        val posX = candidateX ?: (page.paperSize.widthPt / 2f)
        val posY = candidateY ?: (page.marginTop - 20f)

        val stylingData = "bold=$isBold;italic=$isItalic;align=$alignment;fontSize=$fontSizeSp"
        val scaleVal = (fontSizeSp / 14f).coerceIn(0.5f, 3.5f)

        val newSymbol = ScoreSymbol(
            type = SymbolType.TEXT_ANNOTATION,
            category = SymbolCategory.TEMPO_TEXT,
            name = text.take(15),
            x = posX,
            y = posY,
            scale = scaleVal,
            textValue = text,
            customData = stylingData,
            colorHex = colorHex
        )

        val updated = page.symbols + newSymbol
        updateActivePageSymbols(updated)
        _uiState.update { it.copy(selectedSymbolIds = setOf(newSymbol.id)) }
        showNotification("یادداشت متنی افزوده شد")
    }

    fun updateTextAnnotation(
        symbolId: String,
        text: String,
        fontSizeSp: Float = 14f,
        isBold: Boolean = false,
        isItalic: Boolean = false,
        alignment: String = "right",
        colorHex: String = "#1C1A18"
    ) {
        val project = _uiState.value.currentProject ?: return
        val page = project.activePage

        val stylingData = "bold=$isBold;italic=$isItalic;align=$alignment;fontSize=$fontSizeSp"
        val scaleVal = (fontSizeSp / 14f).coerceIn(0.5f, 3.5f)

        val updated = page.symbols.map { sym ->
            if (sym.id == symbolId) {
                sym.copy(
                    textValue = text,
                    name = text.take(15),
                    customData = stylingData,
                    scale = scaleVal,
                    colorHex = colorHex
                )
            } else sym
        }

        updateActivePageSymbols(updated)
        showNotification("یادداشت متنی بروزرسانی شد")
    }

    // --- HELP TOPICS ---

    fun addHelpTopic(title: String, content: String) {
        viewModelScope.launch {
            repository.addHelpTopic(title, content)
            showNotification("مبحث راهنما افزوده شد")
        }
    }

    fun updateHelpTopic(topic: HelpTopicEntity) {
        viewModelScope.launch {
            repository.updateHelpTopic(topic)
            showNotification("مبحث راهنما بروزرسانی شد")
        }
    }

    fun deleteHelpTopic(id: String) {
        viewModelScope.launch {
            repository.deleteHelpTopic(id)
            showNotification("مبحث راهنما حذف شد")
        }
    }

    fun reorderHelpTopics(reordered: List<HelpTopicEntity>) {
        viewModelScope.launch {
            repository.reorderHelpTopics(reordered)
        }
    }

    fun resetHelpTopicsToDefault() {
        viewModelScope.launch {
            repository.resetHelpTopicsToDefault()
            showNotification("مباحث راهنما به حالت پیش‌فرض بازنشانی شدند")
        }
    }

    // --- IMPORT & EXPORT ACTIONS ---

    fun exportToPdf(context: Context) {
        val project = _uiState.value.currentProject ?: return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val file = ScoreExporter.exportToPdf(context, project)
                withContext(Dispatchers.Main) {
                    ScoreExporter.shareFile(context, file, "application/pdf", "اشتراک‌گذاری فایل PDF نت‌نویسی")
                    showNotification("فایل PDF با موفقیت آماده شد")
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    showNotification("خطا در صدور PDF: ${e.localizedMessage}")
                }
            }
        }
    }

    fun exportActivePageImage(context: Context, isPng: Boolean = true) {
        val project = _uiState.value.currentProject ?: return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val file = ScoreExporter.exportPageToImage(context, project.activePage, isPng = isPng)
                val mime = if (isPng) "image/png" else "image/jpeg"
                withContext(Dispatchers.Main) {
                    ScoreExporter.shareFile(context, file, mime, "اشتراک‌گذاری تصویر صفحه")
                    showNotification("تصویر صفحه با کیفیت بالا ایجاد شد")
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    showNotification("خطا در ایجاد تصویر: ${e.localizedMessage}")
                }
            }
        }
    }

    fun exportProjectFile(context: Context) {
        val project = _uiState.value.currentProject ?: return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val file = ScoreExporter.exportProjectFile(context, project)
                withContext(Dispatchers.Main) {
                    ScoreExporter.shareFile(context, file, "application/json", "ارسال فایل قابل ویرایش پروژه")
                    showNotification("فایل پروژه با موفقیت صادر شد")
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    showNotification("خطا در صدور پروژه: ${e.localizedMessage}")
                }
            }
        }
    }

    fun savePdfToUri(context: Context, uri: Uri) {
        val project = _uiState.value.currentProject ?: return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val ok = ScoreExporter.writePdfToUri(context, uri, project)
                withContext(Dispatchers.Main) {
                    if (ok) {
                        showNotification("فایل PDF با موفقیت در محل انتخابی ذخیره شد")
                    } else {
                        showNotification("خطا در ذخیره‌سازی فایل PDF در مسیر انتخابی")
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    showNotification("خطا در نوشتن فایل PDF: ${e.localizedMessage}")
                }
            }
        }
    }

    fun saveImageToUri(context: Context, uri: Uri, isPng: Boolean = true) {
        val project = _uiState.value.currentProject ?: return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val ok = ScoreExporter.writeImageToUri(context, uri, project.activePage, isPng = isPng)
                withContext(Dispatchers.Main) {
                    if (ok) {
                        showNotification("تصویر صفحه با موفقیت در محل انتخابی ذخیره شد")
                    } else {
                        showNotification("خطا در ذخیره‌سازی تصویر در مسیر انتخابی")
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    showNotification("خطا در ذخیره تصویر: ${e.localizedMessage}")
                }
            }
        }
    }

    fun saveProjectToUri(context: Context, uri: Uri) {
        val project = _uiState.value.currentProject ?: return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val ok = ScoreExporter.writeProjectToUri(context, uri, project)
                withContext(Dispatchers.Main) {
                    if (ok) {
                        showNotification("فایل پروژه (.dafnt) با موفقیت در محل انتخابی ذخیره شد")
                    } else {
                        showNotification("خطا در ذخیره فایل پروژه")
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    showNotification("خطا در ذخیره پروژه: ${e.localizedMessage}")
                }
            }
        }
    }

    fun importProjectContent(jsonOrXml: String) {
        viewModelScope.launch(Dispatchers.IO) {
            if (jsonOrXml.contains("score-partwise") || jsonOrXml.contains("<?xml")) {
                val res = ScoreImporter.parseMusicXml(jsonOrXml)
                withContext(Dispatchers.Main) {
                    if (res.isSuccess && res.data != null) {
                        repository.saveProject(res.data)
                        openProject(res.data)
                        val incomp = res.report?.incompatibleElements?.joinToString("، ") ?: ""
                        val msg = "نت‌های MusicXML وارد شدند. (${res.report?.importedNotesCount} نت)" +
                                if (incomp.isNotBlank()) "\nعناصر تطبیق‌یافته: $incomp" else ""
                        showNotification(msg)
                    } else {
                        showNotification(res.errorMessage ?: "خطا در خواندن MusicXML")
                    }
                }
            } else {
                val res = ScoreImporter.parseProjectJson(
                    jsonString = jsonOrXml,
                    context = getApplication(),
                    generateNewId = true
                )
                withContext(Dispatchers.Main) {
                    if (res.isSuccess && res.data != null) {
                        val existingTitles = _uiState.value.projectsList.map { it.title.trim() }
                        val safeTitle = if (existingTitles.contains(res.data.title.trim())) {
                            "${res.data.title} (کپی)"
                        } else {
                            res.data.title
                        }
                        val finalProject = res.data.copy(title = safeTitle)
                        repository.saveProject(finalProject)
                        openProject(finalProject)
                        showNotification("پروژه با موفقیت بارگذاری شد")
                    } else {
                        showNotification(res.errorMessage ?: "فرمت فایل نامعتبر است")
                    }
                }
            }
        }
    }

    fun setReferenceImageUri(uri: String?) {
        _uiState.update {
            it.copy(
                referenceImageUri = uri,
                showReferenceBackdrop = uri != null
            )
        }
    }

    fun toggleReferenceBackdrop() {
        _uiState.update { it.copy(showReferenceBackdrop = !it.showReferenceBackdrop) }
    }

    fun showNotification(msg: String) {
        _uiState.update { it.copy(notificationMessage = msg) }
    }

    fun clearNotification() {
        _uiState.update { it.copy(notificationMessage = null) }
    }
}
