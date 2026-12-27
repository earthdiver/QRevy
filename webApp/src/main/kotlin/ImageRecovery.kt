package qrevy.web
import io.github.earthdiver.qrrepair.core.*
import org.teavm.jso.JSObject

internal object ImageRecovery {
    // Browser sampling has no JVM SHA-256 cache; orchestration and failure handling are shared.
    private val workflow=RecoveryWorkflow(RecoveryEngine()) { image,check ->
        { grid,profile ->
            check()
            val observations=observeModules(image,grid,profile){check();false}
            check()
            MatrixSampler(image,profile).sampleObserved(grid,profile,observations)
        }
    }
    /** Same native reader and verified Java fallback as Android. */
    fun boundaries(o: JSObject, img: LumaImage, cancellation: RecoveryCancellation = RecoveryCancellation.NONE): List<ImageQuad> {
        return boundaryDetection(o, img, cancellation).boundaries
    }

    fun boundaryDetection(o: JSObject, img: LumaImage, cancellation: RecoveryCancellation = RecoveryCancellation.NONE): GridBoundaries {
        cancellation.check()
        val w=o.int("width");val h=o.int("height");val pixels=o.obj("pixels")
        require(w in 1..4096 && h in 1..4096 && w.toLong()*h<=8_000_000 && Interop.length(pixels)==w*h)
        val points=Interop.nativeScan(o,pixels,w,h).obj("boundaries")
        require(Interop.length(points)%8==0 && Interop.length(points)<=128)
        cancellation.check()
        val positioned=(0 until Interop.length(points)/8).map { i ->
            fun p(j:Int):PointD {
                val x=Interop.item(points,i*8+j*2);val y=Interop.item(points,i*8+j*2+1)
                require(x.isFinite() && y.isFinite())
                return PointD(x,y)
            }
            ImageQuad(p(0),p(1),p(2),p(3))
        }.filter { it.hasPosition() }
        if(positioned.isEmpty())return GridBoundaries(ZxingJavaGridDetector.detect(img, cancellation), GridDetectionBackend.ZXING_JAVA)
        return GridBoundaries(positioned, GridDetectionBackend.ZXING_CPP)
    }

    /**
     * Native reading of the image, then of a fixed set of enhanced copies with both standard readers.
     * The readers verify their own decoding; the copies are never shown or saved.
     */
    fun ordinaryRead(o: JSObject, allowFallback: () -> Boolean = { true }): Map<String,Any?>? {
        val w=o.int("width");val h=o.int("height");val pixels=o.obj("pixels")
        require(w in 1..4096 && h in 1..4096 && w.toLong()*h<=8_000_000 && Interop.length(pixels)==w*h)
        val native=Interop.nativeScan(o,pixels,w,h).obj("decoded")
        if(native.str("reader").isNotEmpty()) {
            val bytes=native.obj("bytes")
            return mapOf("text" to native.str("text"),"payloadBytes" to (0 until Interop.length(bytes)).map{Interop.item(bytes,it).toInt()},"reader" to native.str("reader"))
        }
        if(!allowFallback())return null
        val img=image(o)
        val stop=RecoveryCancellation{!allowFallback()}
        fun read(copy:LumaImage,label:String):Map<String,Any?>? {
            val argbCopy=LocalGridSearch.argbPixels(copy,stop)
            val request=Interop.grayRequest(copy.width,copy.height,argbCopy)
            val local=Interop.nativeScan(request,request.obj("pixels"),copy.width,copy.height).obj("decoded")
            if(local.str("reader").isNotEmpty()) {
                val bytes=local.obj("bytes")
                return mapOf("text" to local.str("text"),"payloadBytes" to (0 until Interop.length(bytes)).map{Interop.item(bytes,it).toInt()},
                    "reader" to local.str("reader")+" ($label)")
            }
            if(!allowFallback())return null
            val decoded=StandardQrDecoder.decode(copy.width,copy.height,argbCopy)?:return null
            return mapOf("text" to decoded.text,"dataCodewords" to decoded.rawBytes?.map{it.toInt() and 255},"reader" to "ZXing Java ($label)")
        }
        return try {
            for(copy in EnhancedReadingCopies.copies(img)) {
                if(!allowFallback())break
                read(copy.create(stop),copy.label)?.let { return it }
            }
            null
        } catch(_:RecoveryCancelledException){ null }
    }

    fun hasPreviewGeometry(s: PreprocessSettings,o: JSObject): Boolean =
        Interop.length(o.obj("warp"))>0 ||
            (s.distortionCorrection && o.int("previewGeometryVersion")==1 && quad(o.obj("previewQuad"))!=null)

    fun geometryWithWarp(s: PreprocessSettings,o: JSObject): GridGeometry {
        val w=o.obj("warp");val size=Interop.length(w);val g=geometry(if(hasPreviewGeometry(s,o))quad(o.obj("previewQuad"))?.let { s.copy(manualQuad=it) }?:s else s)
        if(size==0)return g
        require(size in 15..320 && size%5==0)
        val landmarks=(0 until size/5).map { i -> WarpLandmark(PointD(Interop.item(w,i*5),Interop.item(w,i*5+1)),PointD(Interop.item(w,i*5+2),Interop.item(w,i*5+3)),Interop.item(w,i*5+4)) }
        return g.copy(model=GeometryModel.THIN_PLATE_SPLINE,warp=ThinPlateWarp(landmarks)).reanchored()
    }
    /**
     * Preserve the sampled matrix and adjustable corners when moving to detailed analysis.
     * Retries use the original automatic settings.
     */
    internal fun editorState(s: PreprocessSettings,input: QrMatrix,automatic: QuickAutoRecoveryResult?=null): Map<String,Any?> {
        // A selected result supplies its search conditions and, for images, the grid and cell reading.
        val editor=s.forDetailedEditor().let { if(automatic==null)it else it.withSelectedReading(automatic) }
        val adopted=automatic?.selectedEntry?.attempt?.takeIf { s.photographicSource && editor.logicalGridAssigned }
        return mapOf("editorInput" to matrixJson(adopted?.matrix?:input),
            "editorSettings" to settingsJson(editor)+(adopted?.hypothesis?.geometry?.let { mapOf("grid" to grid(it)) }?:emptyMap()),"retrySettings" to settingsJson(s))
    }

    fun grid(g: GridGeometry)=(0 until g.dimension*g.dimension).map { i -> g.moduleToImage((i%g.dimension).toDouble(),(i/g.dimension).toDouble()).let { listOf(it.x,it.y) } }
    fun warp(g: GridGeometry)=g.warp?.landmarks?.flatMap { listOf(it.position.x,it.position.y,it.displacement.x,it.displacement.y,it.smoothing) }
    fun curve(o: JSObject): Any {
        val s=settings(o.obj("settings"));val img=s.analysisImage(image(o));val g=geometry(s)
        val stopped={Interop.stopped(o.obj("stop"))}
        if(stopped())throw RecoveryCancelledException()
        val profile=correctionProfile(s)
        val detector=CurvedGridDetector(img,profile,stopRequested=stopped,maxContourWorkingBytes=16L*1024*1024)
        val counts=mutableMapOf<GridGeometry,Int>()
        fun unknown(g:GridGeometry)=counts.getOrPut(g){geometryRankingUnknownCount(img,g,profile,stopped)}
        var candidates=detector.candidates(g).distinct().sortedBy { quickGeometryScore(img,it,profile) }
            .map { it to unknown(it) }.sortedBy { it.second }.map { it.first }
        if(s.lmCorrectionEnabled)candidates=jointlyRefinedCandidates(candidates,g,::unknown){jointlyRefinedGeometry(img,it,profile,stopped)}
        if(stopped())throw RecoveryCancelledException()
        return mapOf("memoryLimited" to detector.contourMemoryLimited,"candidates" to candidates.mapIndexed { index,it -> curveJson(img,it,profile,unknown(it))+( "refined" to (index==0&&s.lmCorrectionEnabled)) })
    }
    private fun curveJson(img:LumaImage,g:GridGeometry,p:SamplingProfile,unknownCount:Int):Map<String,Any?> = mapOf("quad" to quadJson(g.imageQuad ?: g.moduleCenterQuad()),"warp" to warp(g),"grid" to grid(g),"unknownCount" to unknownCount,"score" to quickGeometryScore(img,g,p))
    private fun correctionProfile(s:PreprocessSettings):SamplingProfile {
        val profile=SamplingProfile(s,samplingInverted(s))
        return if(s.automaticThresholds)profile.copy(settings=s.copy(
            blackMax=profile.provisionalThresholds.blackMax,whiteMin=profile.provisionalThresholds.whiteMin))else profile
    }
    fun refineCurve(o:JSObject):Any {
        val s=settings(o.obj("settings"));val img=s.analysisImage(image(o));val g=geometryWithWarp(s,o.obj("settings"));val p=correctionProfile(s)
        val stopped={Interop.stopped(o.obj("stop"))}
        if(stopped())throw RecoveryCancelledException()
        val refined=jointlyRefinedGeometry(img,g,p,stopped)?:g
        val counts=mutableMapOf<GridGeometry,Int>()
        fun unknown(g:GridGeometry)=counts.getOrPut(g){geometryRankingUnknownCount(img,g,p,stopped)}
        val choices=o.obj("candidates");val count=Interop.length(choices)
        require(count in 0..CurvedGridDetector.MAX_CANDIDATES+2)
        val selected=o.int("selected")
        require(count==0 || selected in 0 until count)
        val order=(0 until count).map { index ->
            val choice=choices.obj(index.toString())
            val candidate=if(index==selected)refined else geometryWithWarp(
                s.copy(manualQuad=requireNotNull(quad(choice.obj("quad")))),choice)
            index to unknown(candidate)
        }.sortedBy { it.second }.map { it.first }
        if(stopped())throw RecoveryCancelledException()
        return curveJson(img,refined,p,unknown(refined))+mapOf("refined" to true,"order" to order.takeIf { count>0 })
    }
    fun recover(o: JSObject): Any {
        val input=readMatrix(o.obj("matrix"));val base=settings(o.obj("settings"));val img=base.analysisImage(image(o));require(base.logicalGridAssigned)
        Editor.validate(input,base)
        val edits=mutableMapOf<Coord,ModuleValue>();val soft=mutableSetOf<Coord>();val priority=mutableSetOf<Coord>()
        for(y in 0 until input.dimension) for(x in 0 until input.dimension) {
            val c=input[x,y];if(c.source.isUserEdit){edits[Coord(x,y)]=c.value;if(c.source==ModuleSource.USER_SOFT)soft+=Coord(x,y)}
            if(c.prioritySearch)priority+=Coord(x,y)
        }
        val g=geometryWithWarp(base,o.obj("settings"))
        val s=base.copy(preRecoveryEdits=edits,preRecoverySoftEdits=soft,preRecoveryPrioritySearch=priority,
            previewGeometry=g.takeIf { base.distortionCorrection || it.warp!=null },lmGeometry=quad(o.obj("settings").obj("lmAppliedQuad"))?.takeIf { o.obj("settings").bool("lmEnabled") }?.let { geometry(base.copy(manualQuad=it)) },manualFinders=base.manualFinders)
        var countText=discoveryProgressText(RecoveryDiscoveryCount.Exact(0));var listText="";var priorityText=ordinaryPriorityText(priority.isNotEmpty());var phaseText=io.github.earthdiver.qrrepair.localizedText("復元を準備中","Preparing repair")
        fun progress(){Interop.progress(listOf(listText.ifBlank { phaseText },countText,priorityText.takeIf { listText.isBlank() }.orEmpty()).filter{it.isNotBlank()}.joinToString("\n"))}
        val checkpoints=RecoveryCheckpoints()
        val retention=RecoveryRetentionBudget()
        val discovery=RecoveryDiscoveryCounter(onChanged={count->countText=discoveryProgressText(count);progress()})
        val listBudget=ListDecodingBudget(onProgress={elapsed,limit->listText=io.github.earthdiver.qrrepair.localizedText("リスト復号による追加探索: 累計${elapsed/1000} / ${limit/1000}秒","List-decoding fallback: ${elapsed/1000} / ${limit/1000}s cumulative");progress()},onIdle={listText="";progress()})
        val r=workflow.run(img,s,retention,
            stopRequested={Interop.stopped(o.obj("stop"))},
            onPartialResult=if(Interop.hasCheckpointListener())({partial->checkpoints.publish(partial.entries.map{it.candidate}){include->ResultInspection.clear();formatResult(partial,input,s,o,includeCandidate=include,checkpoint=true)}})else null,
            onProgress={phase->phaseText="${phase.done} / ${phase.total} · ${phase.message}";progress()},
            discoveryCounter=discovery,
            onPriorityProgress={done,total->priorityText=if(total>0)io.github.earthdiver.qrrepair.localizedText("現在の格子の*探索: $done / ${total}通り","* combinations completed for current grid: $done / $total") else ordinaryPriorityText(priority.isNotEmpty());progress()},
            listDecodingBudget=listBudget)
        ResultInspection.clear()
        return formatResult(r,input,s,o)
    }
    fun formatResult(r:AutoRecoveryResult,input:QrMatrix,s:PreprocessSettings,o:JSObject,automatic:QuickAutoRecoveryResult?=null,includeCandidate:(RecoveryCandidate)->Boolean={true},checkpoint:Boolean=false):Map<String,Any?> {
        fun diagnostic(index:Int):Map<String,Any?> {
            val entry=r.entries[index]
            val presenter=io.github.earthdiver.qrrepair.RecoveryDiagnosticPresenter(io.github.earthdiver.qrrepair.AppLanguageManager.isJapanese)
            val context=io.github.earthdiver.qrrepair.RecoveryDiagnosticContext(r.entries.size,r.searchDiagnostic?.coverageComplete!=true,r.candidatesTruncated,r.searchDiagnostic,entry,selectedCandidateNumber=index+1,discoveredCandidates=r.discoveredCandidates,aggregatesTrials=true,trialCount=r.attemptedGeometries,searchSummaryShownSeparately=true)
            val report=presenter.candidateReport(entry.candidate,entry.attempt.hypothesis.geometry,context)
            return mapOf("retryAvailable" to (r.searchDiagnostic?.singleSegmentRetryAvailable==true),"summary" to resultSummary(r.entries.map{it.candidate},presenter.searchResultDescription(context),entry.candidate),"diagnosticReport" to diagnosticJson(report),"diagnostic" to report.fullText())
        }
        fun formatted():Map<String,Any?> {
            val best=r.bestAttempt
            ResultInspection.failure(best?.matrix?:input,r.bestFailure)
            val presenter=io.github.earthdiver.qrrepair.RecoveryDiagnosticPresenter(io.github.earthdiver.qrrepair.AppLanguageManager.isJapanese)
            val selectedIndex=r.entries.indexOfFirst{it.candidate===automatic?.selected}.coerceAtLeast(0)
            val selectedEntry=r.entries.getOrNull(selectedIndex)
            val context=io.github.earthdiver.qrrepair.RecoveryDiagnosticContext(r.entries.size,r.searchDiagnostic?.coverageComplete!=true,r.candidatesTruncated,r.searchDiagnostic,selectedEntry,selectedCandidateNumber=selectedIndex+1,discoveredCandidates=r.discoveredCandidates,aggregatesTrials=true,trialCount=r.attemptedGeometries,searchSummaryShownSeparately=true)
            val diagnosticReport=selectedEntry?.let{presenter.candidateReport(it.candidate,it.attempt.hypothesis.geometry,context)}?:r.bestFailure?.let{presenter.failureReport(it,best?.hypothesis?.geometry,context)}
            val diagnostic=diagnosticReport?.fullText().orEmpty()
            val nextRetry = QuickAutoCompletionPolicy.offeredRetry(
                if (o.bool("unlimited")) null else if (o.bool("retry")) QuickAutoRetryMode.UNLIMITED else QuickAutoRetryMode.EXTENDED,
                automatic?.failureReason, automatic?.correctedRetryTimedOut == true, automatic?.reducedCopyUnfinished == true)
            val automaticState=if(automatic==null)emptyMap()else mapOf("automatic" to mapOf("selectedIndex" to r.entries.indexOfFirst{it.candidate===automatic.selected},"failureReason" to automatic.failureReason?.name,"report" to automatic.diagnosticReport,"timeLimitsEnabled" to !o.bool("unlimited"),"unverifiedInitialGrid" to automatic.unverifiedInitialGrid,"correctedRetryTimedOut" to automatic.correctedRetryTimedOut,"nextRetry" to nextRetry?.name),"input" to matrixJson(best?.matrix?:input),"settings" to settingsJson(s)) + (best?.let { QuickRecovery.historyState(s,it,r.profile) }?:emptyMap()) + editorState(s,input,automatic)
            val origin=automatic?.contrastGrid?:s.initialGridEstimate
            return mapOf("initialGrid" to origin?.let(::initialGridJson),
                "contrastSampling" to (automatic?.contrastGrid!=null),
                "gridValidation" to (automatic?.contrastGrid?.validation?:s.initialGridValidation)?.name, "candidates" to r.entries.mapIndexedNotNull { i,entry -> if(!includeCandidate(entry.candidate))null else Bridge.candidate(entry.attempt.matrix,entry.candidate) { diagnostic(i) }+mapOf("input" to matrixJson(entry.attempt.matrix),"quad" to quadJson(entry.attempt.hypothesis.geometry.moduleCenterQuad()),"grid" to grid(entry.attempt.hypothesis.geometry)) + if(automatic!=null)QuickRecovery.historyState(s,entry.attempt,entry.profile)else emptyMap() },
                "nextAction" to if(r.entries.isEmpty())failureNextAction(best?.matrix?:input,r.bestFailure,r.searchDiagnostic) else null,"retryAvailable" to (r.searchDiagnostic?.singleSegmentRetryAvailable==true),"retryPromptEligible" to retryPromptEligible(s,r.searchDiagnostic,Interop.stopped(o.obj("stop"))),"summary" to resultSummary(r.entries.map { it.candidate },presenter.searchResultDescription(context),selectedEntry?.candidate),"diagnosticReport" to diagnosticJson(diagnosticReport),"tailAvailable" to (r.entries.any { it.candidate.hasNonCanonicalTail } || tailAvailable(r.entries.isNotEmpty(),r.bestFailure,r.searchDiagnostic)),"diagnostic" to diagnostic,"failure" to unverifiedBody(best?.matrix?:input,r.bestFailure),"failureFormat" to r.bestFailure?.let{mapOf("dataDisplay" to recoveryDataDisplayDefaults(false),"version" to ((best?.matrix?:input).dimension-17)/4,"ecc" to it.ecLevel.name,"mask" to it.dataMask)},"formatAttempts" to r.attemptedGeometries) + automaticState
        }
        Bridge.resultFormatter=::formatted
        val value=formatted()
        return if(checkpoint)value+mapOf("checkpointDiagnostics" to checkpointDiagnostics(r.entries.size,::diagnostic)) else value
    }
}
