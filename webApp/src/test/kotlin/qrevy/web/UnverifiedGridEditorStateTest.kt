package qrevy.web

import io.github.earthdiver.qrrepair.core.*
import org.junit.Test
import kotlin.test.*

class UnverifiedGridEditorStateTest {
    private val quad = ImageQuad(PointD(10.0,10.0),PointD(170.0,10.0),PointD(170.0,170.0),PointD(10.0,170.0))

    @Test fun detailedAnalysisReceivesNoUnverifiedGridWhileRetriesKeepIt() {
        val unverified = PreprocessSettings(lmCorrectionEnabled=false)
            .withInitialGrid(InitialGridEstimate(3,quad,InitialGridSource.ZXING_CPP,unverifiedTimingMismatch=.3))
            .copy(lmCorrectionEnabled=false)
        val state = ImageRecovery.editorState(unverified,QrMatrix(29))
        val editor = state["editorSettings"] as Map<*,*>
        val retry = state["retrySettings"] as Map<*,*>
        assertNull(editor["quad"])
        assertEquals(1,editor["version"])
        assertEquals(false,editor["lmEnabled"])
        assertEquals(21,((state["editorInput"] as Map<*,*>)["text"] as String).trim().lines().size)
        assertNotNull(retry["quad"])
        assertEquals(3,retry["version"])
    }

    @Test fun verifiedGridsReachDetailedAnalysisUnchanged() {
        val verified = PreprocessSettings().withInitialGrid(InitialGridEstimate(3,quad,InitialGridSource.ZXING_CPP))
        val input = QrMatrix(29)
        val state = ImageRecovery.editorState(verified,input)
        assertEquals(state["retrySettings"],state["editorSettings"])
        assertNotNull((state["editorSettings"] as Map<*,*>)["quad"])
    }
}
