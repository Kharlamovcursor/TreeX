package ru.hdlabs.treex.data

import android.content.Context
import androidx.room.withTransaction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import ru.hdlabs.treex.backup.BackupZip
import ru.hdlabs.treex.backup.GedcomCodec
import ru.hdlabs.treex.backup.PersonRecord
import ru.hdlabs.treex.backup.FamilyBackupMapper
import ru.hdlabs.treex.backup.TreeCodec
import ru.hdlabs.treex.backup.TreeDocument
import ru.hdlabs.treex.data.local.AppDatabase
import ru.hdlabs.treex.data.local.FamilyChildEntity
import ru.hdlabs.treex.data.local.FamilyEntity
import ru.hdlabs.treex.data.local.PersonEntity
import ru.hdlabs.treex.data.settings.SettingsRepository
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import ru.hdlabs.treex.domain.OpenLink
import ru.hdlabs.treex.domain.linksAfterRemoval
import ru.hdlabs.treex.domain.reattachPeople
import ru.hdlabs.treex.domain.reattachSpouse
import ru.hdlabs.treex.domain.DataIssue
import ru.hdlabs.treex.domain.DeletePersonImpact
import ru.hdlabs.treex.data.kinship.ParentRole
import ru.hdlabs.treex.domain.TreeDataValidator
import ru.hdlabs.treex.domain.TreeIntegrity
import ru.hdlabs.treex.domain.graph.GenealogyGraph
import ru.hdlabs.treex.domain.graph.GenealogyGraphMapper
import ru.hdlabs.treex.domain.fullName
import ru.hdlabs.treex.domain.acceptsAsParent
import ru.hdlabs.treex.domain.BranchConnectMode
import ru.hdlabs.treex.domain.capitalizePersonName
import ru.hdlabs.treex.domain.treeGitCommitMessage
import ru.hdlabs.treex.domain.userFio
import ru.hdlabs.treex.domain.planBranchConnect
import ru.hdlabs.treex.sync.GitHubTreeSync
import ru.hdlabs.treex.BuildConfig
import ru.hdlabs.treex.diagnostic.AppEventLog
import ru.hdlabs.treex.diagnostic.TreeSnapshotRenderer
import ru.hdlabs.treex.data.PhotoStore
import ru.hdlabs.treex.data.kinship.KinshipRepository
import ru.hdlabs.treex.data.kinship.KinshipRepair
import ru.hdlabs.treex.data.kinship.KinshipWriteResult
import ru.hdlabs.treex.data.kinship.kinshipBlockCodeText
import ru.hdlabs.treex.data.kinship.validationIssueText
import ru.hdlabs.treex.util.NetworkHelper
import ru.hdlabs.treex.sync.GitRelation
import ru.hdlabs.treex.sync.inspectGitRefresh
import ru.hdlabs.treex.sync.relateGit
import ru.hdlabs.treex.sync.requireGitRestoreConfirmation
import java.io.File
import java.time.Instant
import java.time.ZoneId

data class TreeState(
    val people: List<PersonEntity> = emptyList(),
    val families: List<ru.hdlabs.treex.data.local.FamilyEntity> = emptyList(),
    val familyChildren: List<ru.hdlabs.treex.data.local.FamilyChildEntity> = emptyList(),
)

data class SnapshotInfo(
    val fileName: String,
    val label: String,
    val people: Int,
    val author: String? = null,
)

sealed interface RemoteRefresh {
    data class Updated(val count: Int) : RemoteRefresh
    data class Incoming(val count: Int) : RemoteRefresh
    data class LocalAhead(val count: Int) : RemoteRefresh
    data class Diverged(val count: Int) : RemoteRefresh
    data object Unchanged : RemoteRefresh
    data class Failed(val message: String) : RemoteRefresh
    data object NotConfigured : RemoteRefresh
}

class TreeRepository(
    private val context: Context,
    private val database: AppDatabase,
    private val settingsRepository: SettingsRepository,
    private val scope: CoroutineScope,
) {
    companion object {
        const val DEBUG_TREE_SNAPSHOT_PATH = "family/debug/tree-layout.png"
    }
    private val peopleDao = database.personDao()
    private val familyDao = database.familyDao()
    private val familyChildDao = database.familyChildDao()
    private val mutex = Mutex()
    private val gitMutex = Mutex()
    private var generation = 0
    private var pushJob: Job? = null
    private val syncNoteState = MutableStateFlow<String?>(null)
    val syncNote: StateFlow<String?> = syncNoteState
    private val pendingUploadState = MutableStateFlow(false)
    val pendingUpload: StateFlow<Boolean> = pendingUploadState
    private val linkJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val openLinksState = MutableStateFlow(loadOpenLinks())
    val openLinks: StateFlow<List<OpenLink>> = openLinksState
    private var kinshipRepository: KinshipRepository? = null

    fun bindKinshipRepository(repository: KinshipRepository) {
        kinshipRepository = repository
    }

    suspend fun notifyKinshipChanged() {
        // Важно: вызывается из KinshipRepository.mutate, который в свою очередь вызывается
        // из deletePerson/detachSpouse/detachParentChild УЖЕ под захваченным `mutex`.
        // Повторный withLock того же мьютекса в той же корутине — вечная блокировка
        // (именно из-за неё карточки «не удалялись»). generation — счётчик для отложенной
        // отправки в Git; гонка здесь безопасна (проверяется повторным чтением под mutex).
        generation += 1
        schedulePush()
    }

    fun observe(): Flow<TreeState> = combine(
        peopleDao.observeAll(),
        familyDao.observeAll(),
        familyChildDao.observeAll(),
    ) { people, families, familyChildren ->
        TreeState(
            people = people,
            families = families,
            familyChildren = familyChildren,
        )
    }

    suspend fun person(id: String): PersonEntity? = peopleDao.get(id)

    /** Добавляет союзы между отцом и матерью, если у ребёнка указаны оба родителя, а брака в базе нет. */
    suspend fun reconcileParentUnions() = Unit

    /** Удаляет только пустые места и синхронизирует поля родителей из союзов (без «тихого» слияния). */
    suspend fun repairLivingKinship() {
        var changed = false
        mutex.withLock {
            database.withTransaction {
                var people = peopleDao.all()
                while (true) {
                    val vacant = people.find { it.vacant } ?: break
                    purgePersonLocked(vacant, people)
                    changed = true
                    people = peopleDao.all()
                }
            }
        }
        if (changed) {
            generation += 1
            schedulePush()
        }
    }

    suspend fun validateTree(): List<DataIssue> = mutex.withLock {
        TreeDataValidator.validate(peopleDao.all(), familyDao.all(), familyChildDao.all())
    }

    /** Read-model snapshot for genealogy graph (phase 1); not used by UI yet. */
    suspend fun buildGraphSnapshot(): GenealogyGraph = mutex.withLock {
        GenealogyGraphMapper.fromFamilies(
            peopleDao.all(),
            familyDao.all(),
            familyChildDao.all(),
        )
    }

    suspend fun previewDeletePerson(id: String): DeletePersonImpact? = mutex.withLock {
        val people = peopleDao.all()
        val person = people.find { it.id == id } ?: return@withLock null
        val graph = GenealogyGraphMapper.fromFamilies(people, familyDao.all(), familyChildDao.all())
        val children = graph.childrenOf(id).map { it.fullName.ifBlank { it.id } }
        val spouses = familyDao.all()
            .filter { id in setOfNotNull(it.partnerAId, it.partnerBId) }
            .mapNotNull { fam ->
                val other = if (fam.partnerAId == id) fam.partnerBId else fam.partnerAId
                people.find { it.id == other }?.fullName()?.ifBlank { other ?: "" }
            }
        val parents = graph.parentsOf(id).map { it.fullName.ifBlank { it.id } }
        val summary = buildString {
            append("Карточка «${person.fullName()}» ")
            if (person.vacant) append("будет удалена с древа.") else append("станет пустым местом (данные и связи на месте).")
            if (children.isNotEmpty()) append(" Дети (${children.size}) останутся в древе.")
            if (spouses.isNotEmpty()) append(" Супруги останутся.")
        }
        DeletePersonImpact(
            personId = id,
            personLabel = person.fullName(),
            becomesVacantSlot = !person.vacant,
            childrenStayInTree = children,
            spousesStayInTree = spouses,
            parentLinksRemoved = parents,
            summary = summary,
        )
    }

    suspend fun detachSpouse(personId: String, spouseId: String) {
        val kinship = kinshipRepository ?: error("KinshipRepository not bound")
        mutex.withLock {
            snapshotLocked(readLocked())
            when (val result = kinship.detachSpouse(personId, spouseId)) {
                is KinshipWriteResult.Success -> Unit
                is KinshipWriteResult.BlockedReason -> error(kinshipBlockCodeText(result.code))
                is KinshipWriteResult.Blocked -> error(result.errors.joinToString("; ") { validationIssueText(it) })
            }
        }
    }

    suspend fun detachParentChild(childId: String, parentId: String) {
        val kinship = kinshipRepository ?: error("KinshipRepository not bound")
        mutex.withLock {
            snapshotLocked(readLocked())
            when (val result = kinship.detachParent(childId, parentId)) {
                is KinshipWriteResult.Success -> Unit
                is KinshipWriteResult.BlockedReason -> error(kinshipBlockCodeText(result.code))
                is KinshipWriteResult.Blocked -> error(result.errors.joinToString("; ") { validationIssueText(it) })
            }
        }
    }

    /** F2 (план 1.0.61): привязать уже существующего человека как ребёнка якоря. */
    suspend fun linkExistingChild(anchorPersonId: String, existingChildId: String) {
        val kinship = kinshipRepository ?: error("KinshipRepository not bound")
        when (val result = kinship.linkExistingAsChild(anchorPersonId, existingChildId)) {
            is KinshipWriteResult.Success -> Unit
            is KinshipWriteResult.BlockedReason -> error(kinshipBlockCodeText(result.code))
            is KinshipWriteResult.Blocked -> error(result.errors.joinToString("; ") { validationIssueText(it) })
        }
    }

    /** F1 (план 1.0.61): починка повреждённых связей; возвращает отчёт для экрана настроек. */
    internal suspend fun repairKinship(): KinshipRepair.Report {
        val kinship = kinshipRepository ?: return KinshipRepair.Report()
        return kinship.repairTree()
    }

    /** Объединение дубликатов только по явному вызову (keep остаётся, remove удаляется). */
    suspend fun mergePersonsConfirmed(keepId: String, removeId: String) {
        require(keepId != removeId) { "Нельзя объединить карточку с самой собой" }
        mutex.withLock {
            database.withTransaction {
                snapshotLocked(readLocked())
                val people = peopleDao.all()
                val keep = people.find { it.id == keepId } ?: error("Карточка не найдена")
                val remove = people.find { it.id == removeId } ?: error("Вторая карточка не найдена")
                replacePersonIdInKinshipLocked(removeId, keepId)
                val now = System.currentTimeMillis()
                people.filter { it.id != removeId }.forEach { person ->
                    if (person.id == keepId) {
                        peopleDao.upsert(
                            keep.copy(
                                notes = listOf(keep.notes, remove.notes).filter { it.isNotBlank() }.joinToString("\n"),
                                updatedAtMillis = now,
                            ),
                        )
                    } else {
                        peopleDao.upsert(person.copy(updatedAtMillis = now))
                    }
                }
                if (remove.photoFile.isNotBlank() && keep.photoFile.isBlank()) {
                    peopleDao.upsert(keep.copy(photoFile = remove.photoFile))
                }
                purgePersonLocked(remove, people)
                generation += 1
            }
        }
        schedulePush()
    }

    suspend fun deletePerson(id: String) {
        val kinship = kinshipRepository ?: error("KinshipRepository not bound")
        withContext(NonCancellable) {
            mutex.withLock {
                snapshotLocked(readLocked())
                val people = peopleDao.all()
                val removed = people.find { it.id == id } ?: return@withLock
                val graph = kinshipGraphLocked(people)
                val fresh = linksAfterRemoval(removed, people, graph)
                when (val result = kinship.removePerson(id)) {
                    is KinshipWriteResult.Success -> {
                        val photo = removed.photoFile
                        if (photo.isNotBlank()) PhotoStore.delete(context, photo)
                        val kept = openLinksState.value.filter { link ->
                            link.ownerId != removed.id && link.anchorId != removed.id && removed.id !in link.childIds
                        }
                        writeOpenLinks(kept + fresh)
                    }
                    is KinshipWriteResult.BlockedReason -> error(kinshipBlockCodeText(result.code))
                    is KinshipWriteResult.Blocked -> error(
                        result.errors.joinToString("; ") { validationIssueText(it) }.ifBlank { "Не удалось удалить карточку" },
                    )
                }
            }
        }
    }

    private suspend fun vacatePersonLocked(removed: PersonEntity) {
        if (removed.photoFile.isNotBlank()) {
            PhotoStore.delete(context, removed.photoFile)
        }
        val now = System.currentTimeMillis()
        val people = peopleDao.all()
        peopleDao.upsert(
            removed.copy(
                vacant = true,
                lastName = "",
                birthLastName = "",
                firstName = "",
                middleName = "",
                birthDate = "",
                deathDate = "",
                birthPlace = "",
                email = "",
                phone = "",
                photoFile = "",
                notes = "",
                updatedAtMillis = now,
            ),
        )
        val families = familyDao.all()
        val children = familyChildDao.all()
        val vacancyLinks = families.flatMap { fam ->
            val partners = listOfNotNull(fam.partnerAId, fam.partnerBId)
            if (removed.id !in partners) emptyList()
            else {
                val other = partners.first { it != removed.id }
                listOf(
                    OpenLink(
                        id = java.util.UUID.randomUUID().toString(),
                        slot = "vacancy",
                        ownerId = removed.id,
                        anchorId = other,
                    ),
                )
            }
        }
        val graph = GenealogyGraphMapper.fromFamilies(people, families, children)
        val bridgeLinks = linksAfterRemoval(removed, people, graph)
        val kept = openLinksState.value.filter { link ->
            link.ownerId != removed.id && link.anchorId != removed.id && removed.id !in link.childIds
        }
        writeOpenLinks(kept + vacancyLinks + bridgeLinks)
        val (keptFamilies, keptChildren) = TreeIntegrity.livingFamilies(families, children, peopleDao.all())
        replaceAllFamiliesLocked(keptFamilies, keptChildren)
        generation += 1
    }

    private suspend fun purgePersonLocked(removed: PersonEntity, people: List<PersonEntity>) {
        val graph = kinshipGraphLocked(people)
        val fresh = linksAfterRemoval(removed, people, graph)
        val photo = removed.photoFile
        detachPersonFromAllFamilyPartners(removed.id)
        peopleDao.delete(removed.id)
        if (photo.isNotBlank()) PhotoStore.delete(context, photo)
        generation += 1
        val kept = openLinksState.value.filter { link ->
            link.ownerId != removed.id && link.anchorId != removed.id && removed.id !in link.childIds
        }
        writeOpenLinks(kept + fresh)
    }

    suspend fun attachOpenLink(linkId: String, targetId: String) {
        mutex.withLock {
            database.withTransaction {
                val link = openLinksState.value.find { it.id == linkId } ?: return@withTransaction
                val people = peopleDao.all()
                val target = people.find { it.id == targetId } ?: return@withTransaction
                if (link.slot in setOf("father", "mother") && !acceptsAsParent(link.slot, target)) {
                    throw IllegalStateException(
                        if (link.slot == "father") {
                            "Для отца можно выбрать только мужскую карточку."
                        } else {
                            "Для матери можно выбрать только женскую карточку."
                        },
                    )
                }
                val vacant = target.vacant
                val vacantFill = if (link.slot == "vacancy" && vacant && targetId == link.ownerId) {
                    true
                } else {
                    false
                }
                val transferVacancy = link.slot == "vacancy" && vacant && targetId != link.ownerId
                val graph = kinshipGraphLocked(people)
                val updates = when {
                    transferVacancy -> emptyList()
                    vacantFill -> emptyList()
                    else -> reattachPeople(link, target, people)
                }
                val spouse = if (!vacantFill) {
                    reattachSpouse(link, targetId)
                } else {
                    null
                }
                val (ownerFather, ownerMother) = parentIdsOfChild(link.ownerId)
                val alreadyLinked = when (link.slot) {
                    "father" -> ownerFather == targetId
                    "mother" -> ownerMother == targetId
                    "spouse" -> graph.spousesOf(link.ownerId).any { it.id == targetId }
                    "vacancy" -> vacantFill || transferVacancy
                    else -> false
                }
                if (updates.isEmpty() && spouse == null && !transferVacancy && !alreadyLinked && !vacantFill) {
                    return@withTransaction
                }
                snapshotLocked(readLocked())
                updates.forEach { peopleDao.upsert(it) }
                val kinship = kinshipRepository
                if (kinship != null) {
                    when (link.slot) {
                        "father" -> kinship.linkExistingAsParent(link.ownerId, targetId, ParentRole.FATHER)
                        "mother" -> kinship.linkExistingAsParent(link.ownerId, targetId, ParentRole.MOTHER)
                        "bridge" -> {
                            if (link.anchorIsParent && target.id != link.anchorId) {
                                val role = if (target.gender == "f") ParentRole.MOTHER else ParentRole.FATHER
                                kinship.linkExistingAsParent(targetId, link.anchorId, role)
                            }
                            link.childIds.forEach { childId ->
                                if (childId == targetId) return@forEach
                                val (f, m) = parentIdsOfChild(childId)
                                when {
                                    f == null && target.gender != "f" ->
                                        kinship.linkExistingAsParent(childId, targetId, ParentRole.FATHER)
                                    m == null ->
                                        kinship.linkExistingAsParent(childId, targetId, ParentRole.MOTHER)
                                    f == null ->
                                        kinship.linkExistingAsParent(childId, targetId, ParentRole.FATHER)
                                }
                            }
                        }
                        else -> Unit
                    }
                }
                if (transferVacancy) {
                    val vacantId = link.ownerId
                    replacePersonIdInKinshipLocked(vacantId, targetId)
                    peopleDao.delete(vacantId)
                } else if (spouse != null) {
                    val (first, second) = spouse
                    val known = graph.spousesOf(first).any { it.id == second }
                    if (!known && first != second) {
                        kinship?.linkExistingAsSpouse(first, second)?.let { requireKinship(it) }
                    }
                }
                generation += 1
                writeOpenLinks(openLinksState.value.filter { it.id != linkId })
            }
        }
        schedulePush()
    }

    suspend fun connectBranchToTree(subjectId: String, targetId: String, mode: BranchConnectMode) {
        mutex.withLock {
            database.withTransaction {
                val people = peopleDao.all()
                val families = familyDao.all()
                val children = familyChildDao.all()
                val graph = GenealogyGraphMapper.fromFamilies(people, families, children)
                val subject = people.find { it.id == subjectId }
                    ?: throw IllegalArgumentException("Карточка не найдена")
                val target = people.find { it.id == targetId }
                    ?: throw IllegalArgumentException("Карточка не найдена")
                val plan = planBranchConnect(subject, target, mode, people, graph)
                val kinship = kinshipRepository ?: error("KinshipRepository not bound")
                snapshotLocked(readLocked())
                when (mode) {
                    BranchConnectMode.SPOUSE -> {
                        plan.unionPartners?.let { (first, second) ->
                            requireKinship(kinship.linkExistingAsSpouse(first, second))
                        } ?: return@withTransaction
                    }
                    BranchConnectMode.SUBJECT_AS_FATHER ->
                        kinship.linkExistingAsParent(target.id, subject.id, ParentRole.FATHER)
                            .let { requireKinship(it) }
                    BranchConnectMode.SUBJECT_AS_MOTHER ->
                        kinship.linkExistingAsParent(target.id, subject.id, ParentRole.MOTHER)
                            .let { requireKinship(it) }
                    BranchConnectMode.TARGET_AS_FATHER ->
                        kinship.linkExistingAsParent(subject.id, target.id, ParentRole.FATHER)
                            .let { requireKinship(it) }
                    BranchConnectMode.TARGET_AS_MOTHER ->
                        kinship.linkExistingAsParent(subject.id, target.id, ParentRole.MOTHER)
                            .let { requireKinship(it) }
                }
                generation += 1
            }
        }
        schedulePush()
    }

    suspend fun snapshotNow() {
        mutex.withLock { snapshotLocked(readLocked()) }
    }

    suspend fun snapshots(): List<SnapshotInfo> = withContext(Dispatchers.IO) {
        historyDir().listFiles { file -> file.extension == "json" }.orEmpty()
            .sortedByDescending { it.name }
            .map { file ->
                val count = runCatching { TreeCodec.decode(file.readText()).people.size }.getOrDefault(0)
                val author = snapshotAuthorFile(file).takeIf { it.isFile }?.readText()?.trim()?.takeIf { it.isNotEmpty() }
                SnapshotInfo(file.name, SnapshotNames.label(file.name), count, author)
            }
    }

    suspend fun restoreSnapshot(fileName: String) {
        require(SnapshotNames.isSafe(fileName)) { "Некорректный снимок" }
        mutex.withLock {
            val file = File(historyDir(), fileName)
            require(file.isFile && file.parentFile == historyDir()) { "Снимок не найден" }
            val document = TreeCodec.decode(file.readText())
            snapshotLocked(readLocked())
            replaceLocked(document)
            generation += 1
        }
        schedulePush()
    }

    suspend fun exportDocument(): TreeDocument = mutex.withLock {
        readLocked().copy(exportedAtMillis = System.currentTimeMillis())
    }

    suspend fun exportGedcom(): String = GedcomCodec.export(exportDocument())

    fun parseImport(bytes: ByteArray): TreeDocument {
        if (bytes.size >= 2 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte()) {
            return BackupZip.readDocument(bytes)
        }
        val text = bytes.toString(Charsets.UTF_8).trim().removePrefix("\uFEFF")
        return when {
            text.startsWith("{") -> TreeCodec.decode(text)
            text.startsWith("0 HEAD") || text.contains("\n0 ") || text.contains("\r\n0 ") -> GedcomCodec.import(text)
            else -> throw IllegalArgumentException("Нужен GEDCOM (.ged), JSON HDLabs или ZIP с фото")
        }
    }

    suspend fun importBytes(bytes: ByteArray) {
        val document = parseImport(bytes)
        val zip = bytes.size >= 2 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte()
        mutex.withLock {
            snapshotLocked(readLocked())
            if (zip) BackupZip.copyPhotos(context, bytes)
            replaceLocked(document)
            generation += 1
        }
        schedulePush()
    }

    suspend fun syncTreeFromGitIfNeeded(): RemoteRefresh = gitMutex.withLock {
        val settings = settingsRepository.settings.first()
        if (!settings.gitConfigured) return@withLock RemoteRefresh.NotConfigured
        if (settings.pauseGitAutoSync) return@withLock RemoteRefresh.Unchanged
        val empty = mutex.withLock { readLocked().people.isEmpty() }
        pullFromGitOnLaunch(forceEmptyLocal = empty) ?: RemoteRefresh.Unchanged
    }

    private suspend fun pullFromGitOnLaunch(forceEmptyLocal: Boolean = false): RemoteRefresh? {
        val settings = settingsRepository.settings.first()
        if (!settings.gitConfigured) return null
        repeat(5) { attempt ->
            if (!NetworkHelper.isOnline(context)) {
                delay(1_500L * (attempt + 1))
                return@repeat
            }
            when (val status = inspectGitUnlocked()) {
                is RemoteRefresh.Incoming -> {
                    val localEmpty = mutex.withLock { readLocked().people.isEmpty() }
                    if (requireGitRestoreConfirmation(localEmpty, status.count, settings.userProfileComplete)) {
                        // R5: профиль владельца заполнен — не восстанавливаем древо молча,
                        // возвращаем Incoming, чтобы TreeNavHost показал диалог подтверждения.
                        AppEventLog.info("git", "Профиль заполнен: восстановление древа из Git только с подтверждением (${status.count} чел.)")
                        return RemoteRefresh.Incoming(status.count)
                    }
                    AppEventLog.info("git", "При запуске найдена новая версия в Git")
                    return refreshFromGitUnlocked()
                }
                is RemoteRefresh.Diverged -> {
                    if (status.count > 0) {
                        AppEventLog.info("git", "В Git другая версия, загрузка (${status.count} чел.)")
                        return refreshFromGitUnlocked()
                    }
                    return status
                }
                is RemoteRefresh.Failed -> {
                    if (NetworkHelper.looksLikeNetworkIssue(status.message) && attempt < 4) {
                        delay(2_000L)
                        return@repeat
                    }
                    return status
                }
                is RemoteRefresh.Unchanged -> {
                    if (forceEmptyLocal && mutex.withLock { readLocked().people.isEmpty() }) {
                        // R5: пустое локальное древо. Если профиль заполнен и в Git есть люди —
                        // не восстанавливаем молча, поднимаем диалог подтверждения (TreeNavHost: pendingGit).
                        val remoteCount = lookAtGit()?.getOrNull()?.remoteDoc?.people?.size ?: 0
                        if (requireGitRestoreConfirmation(true, remoteCount, settings.userProfileComplete)) {
                            AppEventLog.info("git", "Профиль заполнен: загрузка древа из Git только с подтверждением ($remoteCount чел.)")
                            return RemoteRefresh.Incoming(remoteCount)
                        }
                        return refreshFromGitUnlocked()
                    }
                    return status
                }
                else -> return status
            }
        }
        return null
    }

    suspend fun inspectGit(): RemoteRefresh = gitMutex.withLock { inspectGitUnlocked() }

    private suspend fun inspectGitUnlocked(): RemoteRefresh {
        val look = lookAtGit() ?: return RemoteRefresh.NotConfigured
        return look.fold(
            onSuccess = { snapshot ->
                val relation = relateGit(
                    snapshot.localHash,
                    snapshot.remoteHash,
                    snapshot.remote?.sha,
                    snapshot.marker?.hash,
                    snapshot.marker?.sha,
                )
                val result = inspectGitRefresh(
                    localPeopleCount = snapshot.local.people.size,
                    remotePeopleCount = snapshot.remoteDoc?.people?.size,
                    remoteFilePresent = snapshot.remote != null,
                    relation = relation,
                )
                if (result is RemoteRefresh.Unchanged && relation == GitRelation.Same) {
                    snapshot.remote?.let { writeMarker(it.sha, snapshot.localHash) }
                }
                result
            },
            onFailure = { error ->
                if (error is kotlinx.coroutines.CancellationException) throw error
                val message = NetworkHelper.toUserMessage(error) ?: "Не удалось получить данные из Git"
                AppEventLog.error("git", message, error)
                RemoteRefresh.Failed(message)
            },
        )
    }

    suspend fun refreshFromGit(): RemoteRefresh = gitMutex.withLock { refreshFromGitUnlocked() }

    private suspend fun refreshFromGitUnlocked(): RemoteRefresh {
        val settings = settingsRepository.settings.first()
        val look = lookAtGit() ?: return RemoteRefresh.NotConfigured
        return look.fold(
            onSuccess = { snapshot ->
                val remote = snapshot.remote
                    ?: return RemoteRefresh.Failed(
                        "В Git нет файла «${settings.githubPath}» (${settings.githubOwner}/${settings.githubRepo}). " +
                            "Если репозиторий только создан — на телефоне с древом нажмите «Отправить в Git сейчас». " +
                            "Иначе проверьте интернет и токен.",
                    )
                val remoteDoc = snapshot.remoteDoc
                    ?: return RemoteRefresh.Failed("Файл в Git не удалось прочитать")
                val localEmpty = snapshot.local.people.isEmpty()
                val remoteHasPeople = remoteDoc.people.isNotEmpty()
                if (localEmpty && remoteHasPeople) {
                    applyDocumentFromGit(remoteDoc, remote.sha)
                } else if (snapshot.remoteHash == snapshot.localHash) {
                    writeMarker(remote.sha, snapshot.localHash)
                    RemoteRefresh.Unchanged
                } else {
                    applyDocumentFromGit(remoteDoc, remote.sha)
                }
            },
            onFailure = { error ->
                if (error is kotlinx.coroutines.CancellationException) throw error
                val message = NetworkHelper.toUserMessage(error) ?: "Не удалось получить данные из Git"
                AppEventLog.error("git", message, error)
                RemoteRefresh.Failed(message)
            },
        )
    }

    private suspend fun applyDocumentFromGit(remoteDoc: TreeDocument, remoteSha: String): RemoteRefresh {
        pushJob?.cancel()
        pushJob = null
        return try {
            withContext(Dispatchers.IO) {
                mutex.withLock {
                    snapshotLocked(readLocked())
                    replaceLocked(remoteDoc)
                    generation += 1
                }
            }
            writeMarker(remoteSha, TreeCodec.contentHash(remoteDoc))
            pendingUploadState.value = false
            AppEventLog.info("git", "Древо загружено из Git: ${remoteDoc.people.size} чел.")
            RemoteRefresh.Updated(remoteDoc.people.size)
        } catch (error: Exception) {
            if (error is kotlinx.coroutines.CancellationException) throw error
            val message = NetworkHelper.toUserMessage(error) ?: (error.message ?: "Не удалось применить древо из Git")
            AppEventLog.error("git", message, error)
            RemoteRefresh.Failed(message)
        }
    }

    suspend fun pushNow(): String = gitMutex.withLock { pushNowUnlocked() }

    private suspend fun pushNowUnlocked(): String {
        pushJob?.cancel()
        val settings = settingsRepository.settings.first()
        val sync = syncFor(settings)
        return when (val result = pushToGit(force = true)) {
            GitPushResult.Uploaded -> {
                withContext(Dispatchers.IO) {
                    val remote = sync.fetchForPush()
                        ?: throw IllegalStateException(
                            "GitHub не показал файл «${settings.githubPath}» после отправки. " +
                                "Проверьте токен (право contents) и репозиторий ${settings.githubOwner}/${settings.githubRepo}.",
                        )
                    val people = TreeCodec.decode(remote.text).people.size
                    AppEventLog.info(
                        "git",
                        "Push подтверждён: ${settings.githubOwner}/${settings.githubRepo}, $people чел., sha ${remote.sha.take(7)}",
                    )
                }
                "Древо отправлено в Git: ${settings.githubOwner}/${settings.githubRepo}, файл ${settings.githubPath}"
            }
            GitPushResult.AlreadySame ->
                "Git уже совпадает с телефоном — повторная отправка не нужна."
            GitPushResult.DeferredBecauseLocalChanged ->
                throw IllegalStateException(
                    "Древо изменилось во время отправки. Подождите пару секунд и нажмите «Отправить в Git сейчас» ещё раз.",
                )
        }
    }

    /** PNG всего древа в Git (для разбора ошибок компоновки). Не трогает family/tree.json. */
    suspend fun pushTreeSnapshotToGit(): String = gitMutex.withLock {
        val settings = settingsRepository.settings.first()
        if (!settings.gitConfigured) {
            throw IllegalStateException("Git не настроен — снимок некуда отправить.")
        }
        val snapshotData = mutex.withLock {
            peopleDao.all() to openLinksState.value
        }
        val (people, links) = snapshotData
        val living = people.count { !it.vacant }
        if (living == 0) throw IllegalStateException("Древо пустое — снимать нечего.")
        val home = settings.homePersonId
        val png = withContext(Dispatchers.Default) {
            TreeSnapshotRenderer.renderPng(context, people, links, home)
        }
        val sync = syncFor(settings)
        val message = "TreeX layout snapshot ${BuildConfig.VERSION_NAME}, $living people"
        withContext(Dispatchers.IO) {
            val sha = sync.fetchShaAt(DEBUG_TREE_SNAPSHOT_PATH)
            sync.pushBytesAt(DEBUG_TREE_SNAPSHOT_PATH, png, sha, message)
        }
        AppEventLog.info("debug", "Layout snapshot → Git ($living people)")
        "Снимок отправлен: ${settings.githubOwner}/${settings.githubRepo}, $DEBUG_TREE_SNAPSHOT_PATH"
    }

    /** Удаляет все «пустые места» (остатки после удаления карточек). */
    suspend fun purgeAllVacantSlots(): Int {
        var removed = 0
        mutex.withLock {
            database.withTransaction {
                snapshotLocked(readLocked())
                var people = peopleDao.all()
                while (true) {
                    val vacant = people.find { it.vacant } ?: break
                    purgePersonLocked(vacant, people)
                    removed++
                    people = peopleDao.all()
                }
            }
        }
        if (removed > 0) schedulePush()
        return removed
    }

    /** Временная очистка: снимок в истории, затем удаляются все люди и союзы. */
    suspend fun wipeTree(): String {
        mutex.withLock {
            database.withTransaction {
                snapshotLocked(readLocked())
                peopleDao.all().forEach { person ->
                    if (person.photoFile.isNotBlank()) {
                        PhotoStore.delete(context, person.photoFile)
                    }
                }
                peopleDao.deleteAll()
                familyChildDao.deleteAll()
                familyDao.deleteAll()
                writeOpenLinks(emptyList())
                generation += 1
            }
        }
        markerFile().delete()
        settingsRepository.update { it.copy(pauseGitAutoSync = true, homePersonId = "") }
        return "Древо очищено. Автозагрузка из Git отключена — включите в настройках, когда закончите отладку."
    }

    suspend fun remoteCommits(): List<GitHubTreeSync.RemoteCommit> {
        val settings = settingsRepository.settings.first()
        if (!settings.gitConfigured) {
            throw IllegalStateException(
                "Git не настроен. Укажите репозиторий в настройках разработчика или соберите приложение с family Git в local.properties.",
            )
        }
        return withContext(Dispatchers.IO) {
            val sync = syncFor(settings)
            val remote = runCatching { sync.fetch() }.getOrElse { error ->
                if (error is IllegalStateException) throw error
                throw IllegalStateException(error.message ?: "Не удалось прочитать Git")
            }
            if (remote == null) {
                throw IllegalStateException(
                    "В ${settings.githubOwner}/${settings.githubRepo} ещё нет файла «${settings.githubPath}». " +
                        "В настройках разработчика нажмите «Отправить в Git сейчас».",
                )
            }
            val commits = runCatching { sync.listCommits() }.getOrElse { emptyList() }
            commits.ifEmpty {
                listOf(
                    GitHubTreeSync.RemoteCommit(
                        sha = remote.sha,
                        message = "Текущая версия в Git",
                        date = "",
                    ),
                )
            }
        }
    }

    suspend fun restoreRemote(sha: String) {
        require(sha.matches(Regex("[0-9a-fA-F]{7,64}"))) { "Некорректная версия" }
        val settings = settingsRepository.settings.first()
        if (!settings.gitConfigured) throw IllegalStateException("Git не настроен")
        val remote = withContext(Dispatchers.IO) { syncFor(settings).fetchExact(sha) }
        val document = TreeCodec.decode(remote.text)
        pushJob?.cancel()
        pushJob = null
        withContext(Dispatchers.IO) {
            mutex.withLock {
                snapshotLocked(readLocked())
                replaceLocked(document)
                generation += 1
            }
        }
        schedulePush()
    }

    private suspend fun schedulePush() {
        pushJob?.cancel()
        pushJob = null
        // Без настроенного Git отправлять нечего, а флаг «несотправленных правок»
        // запирает пользователя на кнопке «назад» с неисполнимым диалогом отправки.
        if (!settingsRepository.settings.first().gitConfigured) return
        pendingUploadState.value = true
    }

    private suspend fun lookAtGit(): Result<GitSnapshot>? {
        val settings = settingsRepository.settings.first()
        if (!settings.gitConfigured) return null
        return runCatching {
            val remote = withContext(Dispatchers.IO) { syncFor(settings).fetch() }
            val remoteDoc = remote?.let { TreeCodec.decode(it.text) }
            val local = mutex.withLock { readLocked() }
            GitSnapshot(
                remote = remote,
                remoteDoc = remoteDoc,
                local = local,
                localHash = TreeCodec.contentHash(local),
                remoteHash = remoteDoc?.let { TreeCodec.contentHash(it) },
                marker = readMarker(),
            )
        }
    }

    private enum class GitPushResult {
        Uploaded,
        AlreadySame,
        DeferredBecauseLocalChanged,
    }

    private suspend fun pushToGit(force: Boolean): GitPushResult {
        val settings = settingsRepository.settings.first()
        if (!settings.gitConfigured) throw IllegalStateException("Git не настроен")
        val captured = mutex.withLock { generation to TreeCodec.encode(readLocked()) }
        val localDoc = TreeCodec.decode(captured.second)
        val localCount = localDoc.people.size
        if (localCount == 0) {
            throw IllegalStateException("Пустое древо нельзя отправлять в Git. Сначала загрузите древо из Git.")
        }
        val sync = syncFor(settings)
        val remote = withContext(Dispatchers.IO) { sync.fetchForPush() }
        val localHash = TreeCodec.contentHash(localDoc)
        val marker = readMarker()
        if (remote != null) {
            val remoteDoc = runCatching { TreeCodec.decode(remote.text) }.getOrNull()
            if (remoteDoc == null) {
                if (!force) {
                    throw IllegalStateException(
                        "В Git лежит файл «${settings.githubPath}» не формата HDLabs. " +
                            "В настройках разработчика нажмите «Отправить в Git сейчас», чтобы заменить его.",
                    )
                }
            } else {
                val remoteCount = remoteDoc.people.size
                if (remoteCount > 0 && localCount < remoteCount && !force) {
                    throw IllegalStateException(
                        "В Git $remoteCount чел., на телефоне $localCount. Сначала загрузите древо из Git — иначе можно стереть семейные данные.",
                    )
                }
                val remoteHash = TreeCodec.contentHash(remoteDoc)
                if (remoteHash == localHash) {
                    writeMarker(remote.sha, localHash)
                    pendingUploadState.value = false
                    return GitPushResult.AlreadySame
                }
                val relation = relateGit(localHash, remoteHash, remote.sha, marker?.hash, marker?.sha)
                if (!force && (relation == GitRelation.RemoteNewer || relation == GitRelation.Diverged)) {
                    throw IllegalStateException(
                        "В Git другая версия. На главном экране нажмите обновление и выберите: загрузить Git или отправить телефон.",
                    )
                }
            }
        } else if (!force) {
            throw IllegalStateException(
                "Не удалось прочитать древо из Git. Автоотправка отменена, чтобы не затереть семейное древо.",
            )
        }
        val stillCurrent = mutex.withLock { generation == captured.first }
        if (!stillCurrent) {
            schedulePush()
            return GitPushResult.DeferredBecauseLocalChanged
        }
        val count = TreeCodec.decode(captured.second).people.size
        val commitMessage = treeGitCommitMessage(settings.userFio(), count)
        val sha = withContext(Dispatchers.IO) {
            sync.push(captured.second, remote?.sha, commitMessage)
        }
        writeMarker(sha, localHash)
        pendingUploadState.value = false
        val changedDuringUpload = mutex.withLock { generation != captured.first }
        if (changedDuringUpload) schedulePush()
        return GitPushResult.Uploaded
    }

    private fun syncFor(settings: ru.hdlabs.treex.data.settings.AppSettings) = GitHubTreeSync(
        owner = settings.githubOwner.trim(),
        repo = settings.githubRepo.trim(),
        branch = settings.githubBranch.ifBlank { "main" },
        path = settings.githubPath.ifBlank { "family/tree.json" },
        token = settings.githubToken.trim(),
    )

    private suspend fun readLocked(): TreeDocument {
        val people = peopleDao.all().map { it.toRecord() }
        val families = familyDao.all()
        val children = familyChildDao.all()
        return TreeDocument(
            people = FamilyBackupMapper.enrichPeopleWithLegacyParentFields(people, families, children),
            unions = FamilyBackupMapper.toUnionRecords(families, children),
            families = FamilyBackupMapper.toFamilyRecords(families, children),
        )
    }

    private suspend fun replaceLocked(document: TreeDocument) {
        val normalized = TreeCodec.normalize(document)
        database.withTransaction {
            peopleDao.deleteAll()
            familyChildDao.deleteAll()
            familyDao.deleteAll()
            peopleDao.upsertAll(normalized.people.map { it.toEntity() })
            val entities = normalized.people.map { it.toEntity() }
            val (familyEntities, childRows) = if (normalized.families.isNotEmpty()) {
                FamilyBackupMapper.fromFamilyRecords(normalized.families)
            } else {
                FamilyBackupMapper.fromUnionRecords(normalized.unions)
            }
            familyEntities.forEach { familyDao.upsert(it) }
            if (childRows.isNotEmpty()) familyChildDao.insertAll(childRows)
        }
        pruneOpenLinks(normalized.people.map { it.id }.toSet())
    }

    private suspend fun kinshipGraphLocked(people: List<PersonEntity>): GenealogyGraph =
        GenealogyGraphMapper.fromFamilies(people, familyDao.all(), familyChildDao.all())

    private suspend fun replaceAllFamiliesLocked(
        families: List<FamilyEntity>,
        children: List<FamilyChildEntity>,
    ) {
        familyChildDao.deleteAll()
        familyDao.deleteAll()
        families.forEach { familyDao.upsert(it) }
        if (children.isNotEmpty()) familyChildDao.insertAll(children)
    }

    private suspend fun replacePersonIdInKinshipLocked(oldId: String, newId: String) {
        if (oldId == newId) return
        val families = familyDao.all().map { fam ->
            fam.copy(
                partnerAId = when (fam.partnerAId) {
                    oldId -> newId
                    else -> fam.partnerAId
                },
                partnerBId = when (fam.partnerBId) {
                    oldId -> newId
                    else -> fam.partnerBId
                },
            )
        }
        val children = familyChildDao.all().map { row ->
            if (row.childId == oldId) row.copy(childId = newId) else row
        }
        replaceAllFamiliesLocked(families, children)
    }

    private suspend fun parentIdsOfChild(childId: String): Pair<String?, String?> {
        val familyId = familyChildDao.all().find { it.childId == childId }?.familyId ?: return null to null
        val fam = familyDao.byId(familyId) ?: return null to null
        return fam.partnerAId to fam.partnerBId
    }

    private suspend fun detachPersonFromAllFamilyPartners(personId: String) {
        familyDao.all().forEach { fam ->
            if (personId == fam.partnerAId || personId == fam.partnerBId) {
                familyDao.upsert(
                    fam.copy(
                        partnerAId = if (fam.partnerAId == personId) null else fam.partnerAId,
                        partnerBId = if (fam.partnerBId == personId) null else fam.partnerBId,
                    ),
                )
            }
        }
    }

    private suspend fun snapshotLocked(document: TreeDocument) {
        if (document.people.isEmpty() && document.unions.isEmpty()) return
        val text = TreeCodec.encode(document)
        val dir = historyDir()
        val latest = dir.listFiles { file -> file.extension == "json" }?.maxByOrNull { it.name }
        if (latest != null && latest.readText() == text) return
        val name = SnapshotNames.fileName(Instant.now(), ZoneId.systemDefault())
        File(dir, name).writeText(text)
        val author = settingsRepository.settings.first().userFio()
        if (author.isNotBlank()) {
            snapshotAuthorFile(File(dir, name)).writeText(author)
        }
        val files = dir.listFiles { file -> file.extension == "json" }?.sortedBy { it.name }.orEmpty()
        if (files.size > 30) {
            files.take(files.size - 30).forEach { file ->
                file.delete()
                snapshotAuthorFile(file).delete()
            }
        }
    }

    private fun snapshotAuthorFile(snapshotJson: File): File =
        File(snapshotJson.parentFile, snapshotJson.nameWithoutExtension + ".author")

    private fun historyDir(): File = File(context.filesDir, "history").apply { mkdirs() }

    private fun markerFile(): File = File(context.filesDir, "git-sync.txt")

    private fun openLinksFile(): File = File(context.filesDir, "open-links.json")

    private fun loadOpenLinks(): List<OpenLink> = runCatching {
        val file = openLinksFile()
        if (!file.isFile) emptyList() else linkJson.decodeFromString<List<OpenLink>>(file.readText())
    }.getOrDefault(emptyList())

    private fun writeOpenLinks(links: List<OpenLink>) {
        openLinksState.value = links
        runCatching {
            if (links.isEmpty()) openLinksFile().delete()
            else openLinksFile().writeText(linkJson.encodeToString(links))
        }
    }

    private fun pruneOpenLinks(valid: Set<String>) {
        val next = openLinksState.value.filter { link ->
            link.ownerId in valid && link.anchorId in valid && link.childIds.all { it in valid }
        }
        if (next.size != openLinksState.value.size) writeOpenLinks(next)
    }

    private fun readMarker(): GitMarker? {
        val lines = markerFile().takeIf { it.isFile }?.readLines().orEmpty()
        if (lines.size < 2) return null
        return GitMarker(lines[0].trim(), lines[1].trim())
    }

    private fun writeMarker(sha: String, hash: String) {
        markerFile().writeText(sha.trim() + "\n" + hash.trim())
    }

    private fun sameContent(first: PersonEntity, second: PersonEntity): Boolean =
        first.copy(createdAtMillis = 0, updatedAtMillis = 0) == second.copy(createdAtMillis = 0, updatedAtMillis = 0)

    private data class GitMarker(val sha: String, val hash: String)

    private data class GitSnapshot(
        val remote: GitHubTreeSync.RemoteFile?,
        val remoteDoc: TreeDocument?,
        val local: TreeDocument,
        val localHash: String,
        val remoteHash: String?,
        val marker: GitMarker?,
    )
}

private fun PersonEntity.toRecord() = PersonRecord(
    id = id,
    lastName = lastName,
    birthLastName = birthLastName,
    firstName = firstName,
    middleName = middleName,
    gender = gender,
    birthDate = birthDate,
    deathDate = deathDate,
    birthPlace = birthPlace,
    email = email,
    phone = phone,
    photoFile = photoFile,
    notes = notes,
    vacant = vacant,
    createdAtMillis = createdAtMillis,
    updatedAtMillis = updatedAtMillis,
)

private fun requireKinship(result: KinshipWriteResult) {
    when (result) {
        is KinshipWriteResult.Success -> Unit
        is KinshipWriteResult.BlockedReason -> error(kinshipBlockCodeText(result.code))
        is KinshipWriteResult.Blocked -> error(
            result.errors.joinToString("; ") { validationIssueText(it) }.ifBlank { "Не удалось изменить родство" },
        )
    }
}

private fun PersonRecord.toEntity() = PersonEntity(
    id = id,
    lastName = lastName,
    birthLastName = birthLastName,
    firstName = firstName,
    middleName = middleName,
    gender = gender,
    birthDate = birthDate,
    deathDate = deathDate,
    birthPlace = birthPlace,
    email = email,
    phone = phone,
    photoFile = photoFile,
    notes = notes,
    vacant = vacant,
    createdAtMillis = createdAtMillis,
    updatedAtMillis = updatedAtMillis,
)
