package ru.hdlabs.treex.data.kinship

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.hdlabs.treex.domain.graph.ValidationIssue

/**
 * Ошибки записи в древо раньше доходили до пользователя как сырой код
 * (например, "SLOT_OCCUPIED") или вообще проглатывались. Теперь каждый
 * код и каждая проблема валидации имеют человеческий текст.
 */
class KinshipBlockCodeTextTest {

    @Test
    fun everyBlockCodeHasHumanReadableText() {
        val texts = KinshipBlockCode.entries.map { code ->
            val text = kinshipBlockCodeText(code)
            assertTrue("Пустой текст для кода $code", text.isNotBlank())
            assertTrue("Текст для $code не должен быть сырым именем enum", text != code.name)
            text
        }
        assertEquals(KinshipBlockCode.entries.size, texts.distinct().size)
    }

    @Test
    fun slotOccupiedExplainsThatSpotIsTaken() {
        val text = kinshipBlockCodeText(KinshipBlockCode.SLOT_OCCUPIED)
        assertTrue(text.contains("занято"))
    }

    @Test
    fun personNotFoundExplainsMissingPerson() {
        assertTrue(kinshipBlockCodeText(KinshipBlockCode.PERSON_NOT_FOUND).contains("не найден"))
    }

    @Test
    fun blockedReasonThrowsTranslatedTextInsteadOfRawCode() {
        val result: KinshipWriteResult = KinshipWriteResult.BlockedReason(KinshipBlockCode.ALREADY_HAS_PARENTS)
        val error = assertThrows(IllegalStateException::class.java) { result.requireSuccess() }
        assertEquals(kinshipBlockCodeText(KinshipBlockCode.ALREADY_HAS_PARENTS), error.message)
        assertNotEquals("ALREADY_HAS_PARENTS", error.message)
    }

    @Test
    fun blockedWithCycleIssueKeepsCircleMessage() {
        val result: KinshipWriteResult = KinshipWriteResult.Blocked(
            listOf(ValidationIssue.CycleDetected(listOf("a", "b", "a"))),
        )
        val error = assertThrows(IllegalStateException::class.java) { result.requireSuccess() }
        assertEquals("Такая связь замыкает круг в древе", error.message)
    }

    @Test
    fun blockedIssuesAreTranslatedAndJoined() {
        val result: KinshipWriteResult = KinshipWriteResult.Blocked(
            listOf(
                ValidationIssue.SelfAsParent("p1", "f1"),
                ValidationIssue.DuplicateChildInFamily("f1", "c1"),
            ),
        )
        val error = assertThrows(IllegalStateException::class.java) { result.requireSuccess() }
        val message = error.message.orEmpty()
        assertTrue(message.contains("сам себе родителем"))
        assertTrue(message.contains("Ребёнок уже есть в этой семье"))
    }

    @Test
    fun successPassesWithoutException() {
        KinshipWriteResult.Success(id = "p1").requireSuccess()
    }
}