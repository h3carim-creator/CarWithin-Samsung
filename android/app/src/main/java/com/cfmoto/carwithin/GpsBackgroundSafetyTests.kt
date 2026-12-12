package com.cfmoto.carwithin

internal object GpsBackgroundSafetyTests {
    fun run(): String {
        val results=mutableListOf<Pair<String,Boolean>>()
        fun test(name:String, block:()->Boolean) { results.add(name to try { block() } catch(e:Exception) { false }) }
        fun reject(running:Boolean=true,enabled:Boolean=true,provider:String?="gps",mock:Boolean=false,now:Long=20_000_000_000,fix:Long=19_000_000_000,last:Long=0,lat:Double=1.0,lon:Double=103.0,accuracy:Float?=5f)=GpsInputPolicy.reject(running,enabled,provider,mock,now,fix,last,lat,lon,accuracy)
        test("Valid GPS") { reject()==null }
        val cases=listOf(
            GpsRejectionReason.SERVICE_NOT_RUNNING to reject(running=false),
            GpsRejectionReason.PROVIDER_DISABLED to reject(enabled=false),
            GpsRejectionReason.WRONG_PROVIDER to reject(provider="network"),
            GpsRejectionReason.MOCK_LOCATION to reject(mock=true),
            GpsRejectionReason.INVALID_TIMESTAMP to reject(fix=0),
            GpsRejectionReason.FUTURE_TIMESTAMP to reject(fix=21_000_000_000),
            GpsRejectionReason.STALE_FIX to reject(fix=9_000_000_000),
            GpsRejectionReason.INVALID_COORDINATES to reject(lat=Double.NaN),
            GpsRejectionReason.MISSING_ACCURACY to reject(accuracy=null),
            GpsRejectionReason.INVALID_ACCURACY to reject(accuracy=Float.NaN),
            GpsRejectionReason.LOW_ACCURACY to reject(accuracy=51f),
            GpsRejectionReason.DUPLICATE_TIMESTAMP to reject(last=19_000_000_000),
            GpsRejectionReason.NON_MONOTONIC_TIMESTAMP to reject(last=19_000_000_001))
        cases.forEach { (expected,actual)->test(expected.name){expected==actual} }
        fun record(i:Long,screen:Boolean=true,reason:GpsRejectionReason?=null)=GpsCallbackRecord(i,1,i*1_000_000_000,i*1_000_000_000,screen,5f,"gps",false,reason,0,false,false)
        val h=GpsCallbackHistory(); for(i in 1L..601L) h.add(record(i))
        test("Ring capacity") { h.snapshot().size==600 }
        test("Ring order") { h.snapshot().first().sequence==2L && h.snapshot().last().sequence==601L }
        test("Ring overwrite") { h.overwritten==1L }
        val m=GpsCallbackMetrics(0,true); m.add(record(2)); m.add(record(3)); m.advance(10_000_000_000,true)
        test("Initial gap") { m.report().contains("Initial raw/accepted ms=2000/2000") }
        test("Trailing gap") { m.report().contains("Trailing raw/accepted ms=7000/7000") }
        test("Effective gap") { m.report().contains("Effective longest raw/accepted ms=7000/7000") }
        test("Completed histogram") { m.report().contains("Callback gap: n=1 avg=1000.0 P50=1000 P95=1000 P99=1000 peak=1000") }
        val empty=GpsCallbackMetrics(0,false); empty.advance(60_000_000_000,false)
        test("No callback interval") { empty.report().contains("Effective longest raw/accepted ms=60000/60000") }
        val switched=GpsCallbackMetrics(0,true); switched.add(record(1)); switched.advance(2_000_000_000,false); switched.advance(12_000_000_000,true); switched.add(record(13))
        test("Empty screen-off segment") { switched.report().substringAfter("SCREEN OFF").contains("Effective longest raw/accepted ms=10000/10000") }
        test("Screen-off duration") { switched.report().substringAfter("SCREEN OFF").startsWith("\ndurationNs=10000000000 raw=0") }
        val overflow=GpsCallbackMetrics(0,true); overflow.add(record(1)); overflow.add(record(40))
        test("Histogram overflow") { overflow.report().contains("P99=>30000 peak=39000") }
        val minutes=GpsCallbackMetrics(0,true); minutes.advance(181*60_000_000_000L,true)
        test("Minute capacity") { minutes.report().substringAfter("Minute history").lineSequence().count { it.contains(": onMs=") }==180 }
        val rejected=GpsCallbackMetrics(0,true); rejected.add(record(1,reason=GpsRejectionReason.MOCK_LOCATION)); rejected.advance(3_000_000_000,true)
        test("Rejected not accepted") { rejected.report().contains("raw=1 accepted=0") && rejected.report().contains("MOCK_LOCATION: 1") }
        return buildString { appendLine("GPS core checks: ${results.count{it.second}}/${results.size}"); results.forEach { appendLine("${if(it.second) "PASS" else "FAIL"}: ${it.first}") } }
    }
}
