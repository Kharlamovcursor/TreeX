package ru.hdlabs.treex.sync

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.hdlabs.treex.data.RemoteRefresh

class GitInspectTest {
    @Test
    fun emptyPhonePullsWhenRemoteHasPeople() {
        val result = inspectGitRefresh(
            localPeopleCount = 0,
            remotePeopleCount = 12,
            remoteFilePresent = true,
            relation = GitRelation.Diverged,
        )
        assertTrue(result is RemoteRefresh.Incoming)
        assertTrue((result as RemoteRefresh.Incoming).count == 12)
    }

    @Test
    fun emptyPhoneFailsWhenRemoteFileMissing() {
        val result = inspectGitRefresh(
            localPeopleCount = 0,
            remotePeopleCount = null,
            remoteFilePresent = false,
            relation = GitRelation.RemoteMissing,
        )
        assertTrue(result is RemoteRefresh.Failed)
    }

    @Test
    fun localNewerWithSmallerTreePullsFromGit() {
        val result = inspectGitRefresh(
            localPeopleCount = 1,
            remotePeopleCount = 50,
            remoteFilePresent = true,
            relation = GitRelation.LocalNewer,
        )
        assertTrue(result is RemoteRefresh.Incoming)
    }

    @Test
    fun restoreConfirmationNeededForWipedTreeWithCompleteProfile() {
        // R5: профиль заполнен, локально пусто, в Git есть люди — только с явным подтверждением.
        assertTrue(requireGitRestoreConfirmation(localEmpty = true, remotePeopleCount = 3, userProfileComplete = true))
    }

    @Test
    fun silentRestoreAllowedDuringOnboarding() {
        // R5: профиль пуст (свежая установка/онбординг) — молчаливое восстановление сохраняется.
        assertFalse(requireGitRestoreConfirmation(localEmpty = true, remotePeopleCount = 3, userProfileComplete = false))
    }

    @Test
    fun noConfirmationWhenLocalNotEmpty() {
        assertFalse(requireGitRestoreConfirmation(localEmpty = false, remotePeopleCount = 3, userProfileComplete = true))
    }

    @Test
    fun noConfirmationWhenRemoteEmpty() {
        assertFalse(requireGitRestoreConfirmation(localEmpty = true, remotePeopleCount = 0, userProfileComplete = true))
    }
}
