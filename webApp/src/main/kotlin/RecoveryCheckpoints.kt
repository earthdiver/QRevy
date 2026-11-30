package qrevy.web

import io.github.earthdiver.qrrepair.core.*

/** Transfer unchanged evidence once, replacing it whenever a better derivation is retained. */
internal class RecoveryCheckpoints(
    private val send:(Map<String,Any?>)->Unit={Interop.checkpoint(json(it))},
) {
    private var sequence=0
    private var keys=linkedMapOf<Evidence,Int>()

    // Publication copies annotations. The immutable recovery resources identify the actual route,
    // including its sampled observations, without repeatedly traversing every cell's repair trace.
    private class Evidence(candidate:RecoveryCandidate) {
        private val identity=candidate.identity()
        private val corrected=candidate.correctedInterleaved
        private val extraction=candidate.extraction
        private val repairInfo=candidate.repairInfo
        override fun equals(other:Any?)=other is Evidence && identity==other.identity &&
            corrected===other.corrected && extraction===other.extraction && repairInfo===other.repairInfo
        override fun hashCode()=identity.hashCode()
    }

    fun publish(candidates:List<RecoveryCandidate>,format:((RecoveryCandidate)->Boolean)->Map<String,Any?>) {
        val evidence=candidates.filter{it.isSelectableRecovery}.map(::Evidence).distinct()
        if(evidence==keys.keys.toList())return
        val added=evidence.filter{it !in keys}.toSet()
        val next=evidence.associateWithTo(linkedMapOf()){keys[it]?:++sequence}
        val result=format{Evidence(it) in added}
        send(result+mapOf(
            "candidateKeys" to next.values.toList(),
            "newCandidateKeys" to evidence.filter{it in added}.map{next.getValue(it)},
        ))
        keys=next
    }
}
