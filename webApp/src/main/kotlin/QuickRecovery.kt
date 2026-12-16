package qrevy.web

import io.github.earthdiver.qrrepair.core.*
import org.teavm.jso.JSObject

/** Browser entry points use the same bounded automatic trials as the Android importer. */
internal object QuickRecovery {
    fun run(o: JSObject): Any {
        val trace=if(o.bool("diagnostics"))AutomaticScanTrace()else null
        val stopped={Interop.stopped(o.obj("stop"))}
        val unlimited=o.bool("unlimited")
        // Candidate presentation is outside the search allowance, just like final-result formatting.
        var presentationMillis=0L
        val clockMillis={System.nanoTime()/1_000_000-presentationMillis}
        val text=o.str("action")=="quickRecover"
        val budget=if(unlimited)AutomaticScanBudget.forRetry(stopped,clockMillis,trace,timeLimitsEnabled=false)
            else if(o.num("timeLimitMillis")>0)AutomaticScanBudget(o.num("timeLimitMillis").toLong().coerceIn(1,AutomaticScanBudget.EXTENDED_RETRY_MILLIS),stopped,clockMillis=clockMillis,trace=trace,sliceMultiplier=3)
            else if(text)AutomaticScanBudget.forTextImport(o.bool("firstRun"),stopped,clockMillis=clockMillis,trace=trace)
            else AutomaticScanBudget.forImport(o.bool("firstRun"),stopped,clockMillis=clockMillis,trace=trace)
        if(!text && o.bool("tryOrdinary")) {
            val ordinary=ImageRecovery.ordinaryRead(o){!budget.stopped()}
            if(ordinary!=null)return mapOf("ordinary" to ordinary)
        }
        var s=settings(o.obj("settings"))
        val img:LumaImage
        val initial:QrMatrix
        var allowContrast=false
        if(text){
            initial=readMatrix(o.obj("matrix"))
            val n=initial.dimension;val size=(n+8)*8
            img=LumaImage(size,size,IntArray(size*size){i->
                val x=i%size/8-4;val y=i/size/8-4
                if(x !in 0 until n||y !in 0 until n)255 else when(initial[x,y].value){ModuleValue.ZERO->255;ModuleValue.ONE->0;else->128}
            })
            val first=35.5;val last=first+(n-1)*8
            val orientation=QrTextMatrixOrientationEstimator.estimate(initial)
            val finders=orientation?.finderCenters?.mapValues{(_,cell)->PointD(first+cell.x*8,first+cell.y*8)}.orEmpty()
            val priority=initial.prioritySearchCoordinates().map{Coord(it.first,it.second)}.toSet()
            s=s.copy(version=(n-17)/4,photographicSource=false,automaticThresholds=false,
                manualQuad=ImageQuad(PointD(first,first),PointD(last,first),PointD(last,last),PointD(first,last)),
                logicalGridAssigned=finders.isNotEmpty(),manualFinders=finders,blackMax=64,whiteMin=192,polarity=PolarityMode.NORMAL,
                confirmedFinderPolarity=if(finders.isNotEmpty())FinderPolarity.NORMAL else FinderPolarity.UNKNOWN,preRecoveryEdits=priority.associateWith{ModuleValue.ERASED},preRecoverySoftEdits=emptySet(),
                preRecoveryPrioritySearch=priority)
        }else{
            // Center-brightness and corrected readings are outcomes of this run, never inputs from earlier work.
            s=s.copy(useUniformRegionUnknowns=true,decideShiftSensitiveCells=false,localContrastSampling=false)
            img=image(o)
            val reusedGrid=o.bool("retry")&&s.manualQuad!=null
            if(s.manualQuad==null){
                s=prepareImageSettings(s,RecoveryCancellation{budget.stopped()},retry=o.bool("retry"),
                    thresholds={InitialThresholdEstimator.estimate(adjustedBitmap(o))},
                    colors={InitialThresholdEstimator.estimate(android.graphics.Bitmap(img.width,img.height,requireNotNull(img.rgbPixels)))},
                    estimateGrid={cancellation->
                        val detected=ImageRecovery.boundaryDetection(o,img,cancellation)
                        allowContrast=detected.boundaries.size<=1
                        BrowserInitialGridEstimator.estimate(img,detected,cancellation,trace?.gridObserver(),unverifiedFallback=true,boundedImport=true,
                        detectNormalized=BrowserInitialGridEstimator::normalizedBoundaries)})
            }else if(o.bool("retry")&&o.bool("unverifiedGrid")){
                // A retry reuses the earlier grid from its settings; keep reporting that it was unverified.
                s=s.copy(unverifiedInitialGrid=true)
            }
            // A bounded retry may also spend its remaining time on corrected pixels.
            if(reusedGrid)allowContrast=true
            initial=s.manualQuad?.takeUnless{budget.stopped()}?.let{io.github.earthdiver.qrrepair.PreRecoveryPreviewSampler().sample(img,geometry(s),SamplingProfile(s,samplingInverted(s)),s.logicalGridAssigned).first}?:QrMatrix(17+4*s.version)
        }
        val checkpoints=RecoveryCheckpoints()
        val partial:((AutoRecoveryResult)->Unit)?=if(Interop.hasCheckpointListener())({recovery->
            val started=System.nanoTime()/1_000_000
            try {
                checkpoints.publish(recovery.entries.map{it.candidate}){include->
                    ResultInspection.clear()
                    ImageRecovery.formatResult(recovery,initial,s,o,
                        QuickAutoRecoveryResult(recovery,failureReason=QuickAutoFailureReason.INTERRUPTED,
                            unverifiedInitialGrid=QuickAutoRecovery.startsFromUnverifiedGrid(s,text)),include,checkpoint=true)
                }
            } finally { presentationMillis+=System.nanoTime()/1_000_000-started }
        })else null
        val result=if(text)QuickAutoRecovery().runTextMatrix(img,s,budget,partial)
            else runPreparedImage(img,s,budget,separateRepairBudget=!unlimited&&o.num("timeLimitMillis")<=0,onPartialResult=partial,allowContrast=allowContrast,extendedRetry=!unlimited&&o.num("timeLimitMillis")>0)
        ResultInspection.clear()
        return ImageRecovery.formatResult(result.recovery,initial,s,o,result)
    }

    /** Match Android import preparation: classify tones before spending the grid allowance. */
    internal fun prepareImageSettings(saved:PreprocessSettings,cancellation:RecoveryCancellation,retry:Boolean=false,
        thresholds:()->InitialThresholdEstimate?,colors:()->InitialThresholdEstimate?,
        estimateGrid:(RecoveryCancellation)->InitialGridEstimate?):PreprocessSettings {
        var settings=saved
        var grid:InitialGridEstimate?=null
        try {
            cancellation.check()
            if(!retry){
                val tones=thresholds()
                val original=colors()
                settings=settings.copy(blackMax=tones?.blackMax?:96,whiteMin=tones?.whiteMin?:160,
                    provisionalBlackMax=tones?.blackMax?:96,provisionalWhiteMin=tones?.whiteMin?:160,
                    unknownColorClusters=original?.unknownColorClusters.orEmpty())
            }
            grid=estimateGrid(cancellation)
        }catch(_:RecoveryCancelledException){}
        if(retry && grid==null)return saved
        return settings.withInitialGrid(grid).copy(lmCorrectionEnabled=saved.lmCorrectionEnabled,
            photographicSource=true).withInitialErrorLimits()
    }

    /** Preserve a missing grid's preparation timeout when repair receives a fresh allowance. */
    internal fun runPreparedImage(image:LumaImage,settings:PreprocessSettings,
        preparationBudget:AutomaticScanBudget,separateRepairBudget:Boolean,onPartialResult:((AutoRecoveryResult)->Unit)?=null,allowContrast:Boolean=false,extendedRetry:Boolean=false):QuickAutoRecoveryResult {
        val repairBudget=if(separateRepairBudget)preparationBudget.repairAfterPreparation()else preparationBudget
        val engine=QuickAutoRecovery()
        val original=engine.run(image,settings,repairBudget,onPartialResult)
        val result=if(allowContrast&&(separateRepairBudget||extendedRetry))
            engine.retryLocalContrast(original,image,settings,repairBudget,BrowserInitialGridEstimator::normalizedBoundaries)
        else original
        return if(result.selected==null&&settings.manualQuad==null&&preparationBudget.stopReason()=="TOTAL_TIME_LIMIT"&&
            result.failureReason in setOf(null,QuickAutoFailureReason.NO_INITIAL_GRID,QuickAutoFailureReason.TIME_LIMIT)) {
            val trace=preparationBudget.trace
            trace?.event("IMPORT_FINISH","failure=TIME_LIMIT stage=INITIAL_GRID")
            result.copy(failureReason=QuickAutoFailureReason.TIME_LIMIT,diagnosticReport=trace?.report())
        }else result
    }

    fun historyState(saved:PreprocessSettings,attempt:GeometryAttempt,profile:SamplingProfile?):Map<String,Any?> {
        val g=attempt.hypothesis.geometry
        val actual=profile?.settings?:saved
        val assumption=when {
            actual.assumeUtf8ByteSegments&&actual.trustKnownPayloadCount->AutomaticScanAssumption.UTF8_SINGLE_SEGMENT
            actual.assumeUtf8ByteSegments->AutomaticScanAssumption.UTF8
            actual.trustKnownPayloadCount->AutomaticScanAssumption.SINGLE_SEGMENT
            actual.effectiveDataEccMismatchLimit==0->AutomaticScanAssumption.EXACT_KNOWN_BITS
            else->AutomaticScanAssumption.NONE
        }
        val selected=observationSettings(saved,g,profile?.inverted?:false).copy(initialGridEstimate=actual.initialGridEstimate,
            decideShiftSensitiveCells=actual.decideShiftSensitiveCells,localContrastSampling=actual.localContrastSampling).copy(
            blackMax=attempt.samplingStats.thresholds?.blackMax?:actual.blackMax,
            whiteMin=attempt.samplingStats.thresholds?.whiteMin?:actual.whiteMin)
        return mapOf("settings" to (settingsJson(selected)+mapOf("grid" to ImageRecovery.grid(g))),"input" to matrixJson(attempt.matrix),
            "automaticScanAssumption" to assumption.name,"automaticScanListExtension" to if(actual.listDecodingAdditionalErrors==2)2 else 1,
            "samplingInverted" to (profile?.inverted?:false))
    }

    /** Conditions used to display/replay evidence; never an assignment to editable preferences. */
    internal fun observationSettings(saved:PreprocessSettings,g:GridGeometry?,inverted:Boolean):PreprocessSettings =
        saved.copy(version=g?.version?:saved.version,manualQuad=g?.moduleCenterQuad()?:saved.manualQuad,
            logicalGridAssigned=true,visibleFinderRole=null,
            previewGeometry=g?.takeIf{it.warp!=null},distortionCorrection=saved.distortionCorrection||g?.warp!=null,lmGeometry=null,
            confirmedFinderPolarity=if(inverted)FinderPolarity.INVERTED else FinderPolarity.NORMAL)

}
