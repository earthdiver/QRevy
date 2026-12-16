package qrevy.web

import io.github.earthdiver.qrrepair.core.*
import org.junit.Test
import kotlin.test.*

class UnverifiedGridEditorStateTest {
    private val quad = ImageQuad(PointD(10.0,10.0),PointD(170.0,10.0),PointD(170.0,170.0),PointD(10.0,170.0))

    @Test fun detailedAnalysisAndRetriesKeepProvisionalCornersAndSampledCells() {
        val unverified = PreprocessSettings(lmCorrectionEnabled=false)
            .withInitialGrid(InitialGridEstimate(3,quad,InitialGridSource.ZXING_CPP,unverifiedTimingMismatch=.3))
            .copy(lmCorrectionEnabled=false)
        val state = ImageRecovery.editorState(unverified,QrMatrix(29))
        val editor = state["editorSettings"] as Map<*,*>
        val retry = state["retrySettings"] as Map<*,*>
        assertEquals(quadJson(quad), editor["quad"])
        assertEquals(3,editor["version"])
        assertEquals(false,editor["lmEnabled"])
        assertEquals(29,((state["editorInput"] as Map<*,*>)["text"] as String).trim().lines().size)
        assertNotNull(retry["quad"])
        assertEquals(3,retry["version"])
        assertEquals("UNVERIFIED", editor["gridValidation"])
        assertEquals("ZXING_CPP", (editor["initialGrid"] as Map<*,*>)["source"])
        assertEquals(editor["initialGrid"], retry["initialGrid"])
        val changed = settingsJson(unverified.copy(manualQuad = quad.copy(topLeft = PointD(12.0, 10.0))))
        assertEquals("MODIFIED", changed["gridValidation"])
        assertEquals(false, changed["unverifiedInitialGrid"])
        assertEquals(editor["initialGrid"], changed["initialGrid"])
    }

    @Test fun verifiedGridsReachDetailedAnalysisUnchanged() {
        val verified = PreprocessSettings().withInitialGrid(InitialGridEstimate(3,quad,InitialGridSource.ZXING_CPP))
        val input = QrMatrix(29)
        val state = ImageRecovery.editorState(verified,input)
        assertEquals(state["retrySettings"],state["editorSettings"])
        assertNotNull((state["editorSettings"] as Map<*,*>)["quad"])
    }
}
