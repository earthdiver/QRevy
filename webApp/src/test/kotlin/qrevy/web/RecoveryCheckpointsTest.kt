package qrevy.web

import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder
import io.github.earthdiver.qrrepair.core.*
import org.junit.Assert.*
import org.junit.Test

class RecoveryCheckpointsTest {
    private fun candidate():RecoveryCandidate {
        val qr=Encoder.encode("CHECKPOINT EVIDENCE",ErrorCorrectionLevel.M)
        val matrix=QrMatrix(qr.matrix.width)
        for(y in 0 until matrix.dimension)for(x in 0 until matrix.dimension)
            matrix.set(x,y,if(qr.matrix.get(x,y).toInt()==1)ModuleValue.ONE else ModuleValue.ZERO,1f,ModuleSource.IMAGE)
        return RecoveryEngine().recover(matrix,formatConstraint=QrFormatConstraint(qr.ecLevel,qr.maskPattern)).first()
    }

    @Test fun unchangedEvidenceIsNotTransferredAgainWhenSearchAnnotationsChange() {
        val sent=mutableListOf<Map<String,Any?>>()
        val checkpoints=RecoveryCheckpoints{sent+=it}
        val first=candidate()
        fun publish(c:RecoveryCandidate)=checkpoints.publish(listOf(c)){include->
            mapOf("candidates" to listOf(c).filter(include))
        }
        publish(first)
        publish(first.copy(searchDiagnostic=first.searchDiagnostic?.copy(unsearched=true),derivationsOmitted=true))
        assertEquals(1,sent.size)
        assertEquals(listOf(first),sent.single()["candidates"])
    }

    @Test fun sameQrWithNewObservationsOrRepairEvidenceReplacesTheRetainedSnapshot() {
        val sent=mutableListOf<Map<String,Any?>>()
        val checkpoints=RecoveryCheckpoints{sent+=it}
        val first=candidate()
        val observations=first.copy(extraction=candidate().extraction)
        val repair=observations.copy(repairInfo=observations.repairInfo.toMutableList())
        for(c in listOf(first,observations,repair))checkpoints.publish(listOf(c)){include->
            mapOf("candidates" to listOf(c).filter(include))
        }
        assertEquals(3,sent.size)
        sent.zip(listOf(first,observations,repair)).forEach{(snapshot,expected)->
            assertSame(expected,(snapshot.getValue("candidates") as List<*>).single())
            assertEquals(snapshot["candidateKeys"],snapshot["newCandidateKeys"])
        }
        assertEquals(3,sent.map{it["candidateKeys"]}.distinct().size)
    }
}
