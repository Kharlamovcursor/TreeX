package ru.hdlabs.treex.ui.tree

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import ru.hdlabs.treex.domain.graph.GenealogyGraph
import ru.hdlabs.treex.domain.graph.Person
import ru.hdlabs.treex.ui.components.HdPrimaryButton
import ru.hdlabs.treex.ui.components.HdSecondaryButton
import ru.hdlabs.treex.ui.theme.HdTextPrimary
import ru.hdlabs.treex.ui.theme.HdTextSecondary

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PersonBottomSheet(
    sheet: BottomSheetState,
    graph: GenealogyGraph,
    onDismiss: () -> Unit,
    onEditPerson: (String) -> Unit,
    onAddRelative: (anchorPersonId: String, kind: RelativeKind) -> Unit,
    onNavigateAdd: (anchorPersonId: String, role: String) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        when (sheet) {
            is BottomSheetState.PersonDetails -> {
                val person = graph.person(sheet.personId) ?: return@ModalBottomSheet
                PersonSheetContent(
                    person = person,
                    graph = graph,
                    onEdit = { onEditPerson(person.id) },
                    onAddFather = {
                        onNavigateAdd(person.id, "father")
                        onDismiss()
                    },
                    onAddMother = {
                        onNavigateAdd(person.id, "mother")
                        onDismiss()
                    },
                    onAddSpouse = {
                        onNavigateAdd(person.id, "spouse")
                        onDismiss()
                    },
                    onAddChild = {
                        onNavigateAdd(person.id, "child")
                        onDismiss()
                    },
                )
            }
            is BottomSheetState.AddRelative -> {
                Column(Modifier.padding(16.dp)) {
                    val title = when (sheet.kind) {
                        RelativeKind.PARENT -> "Кого добавить к этому человеку?"
                        RelativeKind.SPOUSE -> "Добавить супруга"
                        RelativeKind.CHILD -> "Добавить ребёнка"
                    }
                    Text(title, color = HdTextPrimary)
                    Spacer(Modifier.height(8.dp))
                    when (sheet.kind) {
                        // Явный выбор роли: раньше сюда всегда уходил "father",
                        // и мать добавлялась как отец.
                        RelativeKind.PARENT -> {
                            HdPrimaryButton("Добавить отца") {
                                onNavigateAdd(sheet.anchorPersonId, "father")
                                onDismiss()
                            }
                            HdPrimaryButton("Добавить мать") {
                                onNavigateAdd(sheet.anchorPersonId, "mother")
                                onDismiss()
                            }
                        }
                        RelativeKind.SPOUSE -> HdPrimaryButton("Создать через редактор") {
                            onNavigateAdd(sheet.anchorPersonId, "spouse")
                            onDismiss()
                        }
                        RelativeKind.CHILD -> HdPrimaryButton("Создать через редактор") {
                            onNavigateAdd(sheet.anchorPersonId, "child")
                            onDismiss()
                        }
                    }
                    HdSecondaryButton("Отмена", onClick = onDismiss)
                }
            }
        }
    }
}

@Composable
private fun PersonSheetContent(
    person: Person,
    graph: GenealogyGraph,
    onEdit: () -> Unit,
    onAddFather: () -> Unit,
    onAddMother: () -> Unit,
    onAddSpouse: () -> Unit,
    onAddChild: () -> Unit,
) {
    Column(Modifier.padding(16.dp).fillMaxWidth()) {
        Text(person.fullName, color = HdTextPrimary)
        val dates = listOfNotNull(person.birthDate, person.deathDate).joinToString(" – ")
        if (dates.isNotBlank()) Text(dates, color = HdTextSecondary)
        Spacer(Modifier.height(8.dp))
        Text("Родители: ${graph.parentsOf(person.id).joinToString { it.fullName }}", color = HdTextSecondary)
        Text("Супруги: ${graph.spousesOf(person.id).joinToString { it.fullName }}", color = HdTextSecondary)
        Text("Дети: ${graph.childrenOf(person.id).joinToString { it.fullName }}", color = HdTextSecondary)
        Spacer(Modifier.height(12.dp))
        HdSecondaryButton("Добавить отца", onClick = onAddFather)
        HdSecondaryButton("Добавить мать", onClick = onAddMother)
        HdSecondaryButton("Добавить супруга", onClick = onAddSpouse)
        HdSecondaryButton("Добавить ребёнка", onClick = onAddChild)
        Spacer(Modifier.height(8.dp))
        HdPrimaryButton("Редактировать", onClick = onEdit)
    }
}
