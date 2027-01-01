package qrevy.web

import io.github.earthdiver.qrrepair.core.*
import org.junit.Test
import kotlin.test.*

class GridEditorStateTest {
    private val quad = ImageQuad(PointD(10.0,10.0),PointD(170.0,10.0),PointD(170.0,170.0),PointD(10.0,170.0))

    @Test fun editorAndRetriesReceiveTheSameGridAndSampledCells() {
        for (mismatch in listOf(null, .3)) {
            val settings = PreprocessSettings()
                .withInitialGrid(InitialGridEstimate(3,quad,InitialGridSource.ZXING_CPP,timingMismatch=mismatch))
                .copy(lmCorrectionEnabled=false)
            val state = ImageRecovery.editorState(settings,QrMatrix(29))
            val editor = state["editorSettings"] as Map<*,*>
            assertEquals(state["retrySettings"],editor)
            assertEquals(quadJson(quad), editor["quad"])
            assertEquals(3,editor["version"])
            assertEquals(false,editor["lmEnabled"])
            assertEquals(29,((state["editorInput"] as Map<*,*>)["text"] as String).trim().lines().size)
            val grid = editor["initialGrid"] as Map<*,*>
            assertEquals("ZXING_CPP", grid["source"])
            assertFalse("validation" in grid)
            // Moving a corner does not rewrite where the grid came from.
            val changed = settingsJson(settings.copy(manualQuad = quad.copy(topLeft = PointD(12.0, 10.0))))
            assertEquals(grid, changed["initialGrid"])
        }
    }
}
