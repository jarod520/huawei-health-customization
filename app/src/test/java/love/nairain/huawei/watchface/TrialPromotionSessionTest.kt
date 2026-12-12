package love.nairain.huawei.watchface

import love.nairain.huawei.watchface.TrialPromotionSession.Result
import org.junit.Assert.*
import org.junit.Test

class TrialPromotionSessionTest {
    @Test fun completionSupportsIndependentArbitraryFaceIdsAndVersions() {
        val first = TrialPromotionSession("2185558133_2.1.3")
        val second = TrialPromotionSession("1234567890_4.7.8")
        assertFalse(first.claimLegacyCommand(7, second.taskId))
        assertTrue(second.claimLegacyCommand(7, second.taskId))
        assertTrue(first.claimLegacyCommand(7, first.taskId))
        assertEquals(Result.SUCCESS, first.response(103, first.taskId))
        assertEquals(Result.WAITING, second.response(105, second.taskId))
        assertEquals(Result.SUCCESS, second.response(103, second.taskId))
    }

    @Test fun legacyCommandIsLimitedToOneMatchingPendingPromotion() {
        val session = TrialPromotionSession("123_2.0")
        assertFalse(session.claimLegacyCommand(1, "123_2.0"))
        assertFalse(session.claimLegacyCommand(7, "456_2.0"))
        assertTrue(session.claimLegacyCommand(7, "123_2.0"))
        assertFalse(session.claimLegacyCommand(7, "123_2.0"))
        val expired = TrialPromotionSession("123_2.0")
        assertTrue(expired.fail())
        assertFalse(expired.claimLegacyCommand(7, "123_2.0"))
        val completed = TrialPromotionSession("123_2.0")
        assertEquals(Result.SUCCESS, completed.response(103, "123_2.0"))
        assertFalse(completed.claimLegacyCommand(7, "123_2.0"))
    }

    @Test fun receivingCommandDoesNotConfirmPermanentInstallation() {
        val session = TrialPromotionSession("123_2.0")
        assertEquals(Result.WAITING, session.response(105, "123_2.0"))
        assertEquals(Result.SUCCESS, session.response(103, "123_2.0"))
        assertEquals(Result.IGNORE, session.response(103, "123_2.0"))
        assertFalse(session.fail())
    }

    @Test fun unrelatedOrMissingIdentityCannotConfirmConversion() {
        for (identity in listOf("456_2.0", "123_3.0", null)) {
            val session = TrialPromotionSession("123_2.0")
            assertEquals(Result.FAILURE, session.response(103, identity))
            assertEquals(Result.IGNORE, session.response(103, "123_2.0"))
        }
    }

    @Test fun rejectionAndTimeoutCannotBeOverwrittenByLateSuccess() {
        for (code in listOf(-1, 1, 104, 100014)) {
            val session = TrialPromotionSession("123_2.0")
            assertEquals(Result.FAILURE, session.response(code, "123_2.0"))
            assertEquals(Result.IGNORE, session.response(103, "123_2.0"))
        }
        val session = TrialPromotionSession("123_2.0")
        assertTrue(session.fail())
        assertEquals(Result.IGNORE, session.response(103, "123_2.0"))
    }
}
