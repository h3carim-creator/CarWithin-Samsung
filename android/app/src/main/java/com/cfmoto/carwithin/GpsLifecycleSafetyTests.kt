package com.cfmoto.carwithin

internal object GpsLifecycleSafetyTests {
    private class Fake : GpsWakeLockBackend {
        var held=false; var acquisitions=0; var releases=0
        var failAcquire=false; var failRelease=false; var failStatus=false
        override fun isHeld(): Boolean { check(!failStatus); return held }
        override fun acquire(timeoutMs: Long) { acquisitions++; check(timeoutMs==120_000L); check(!failAcquire); held=true }
        override fun release() { releases++; check(!failRelease); held=false }
    }
    fun run(): String {
        val results=mutableListOf<Pair<String,Boolean>>()
        fun test(name:String, block:()->Boolean) { results.add(name to try { block() } catch(e:Exception) { false }) }
        var now=0L; val f=Fake(); val c=GpsWakeLockController({f},{now})
        test("Default OFF") { c.tick(false)&&f.acquisitions==0&&c.safe }
        test("Acquire ON") { c.tick(true)&&f.held&&f.acquisitions==1 }
        now=59_999; test("No early renewal") { c.tick(true)&&f.acquisitions==1 }
        now=60_000; test("Renewal") { c.tick(true)&&f.acquisitions==2 }
        test("Normal release") { c.release()&&c.safe&&!f.held }
        test("No stale renewal") { !c.tick(true)&&f.acquisitions==2 }
        test("Idempotent stop") { c.release()&&f.releases==1 }
        val a=Fake().apply{failAcquire=true}; val ac=GpsWakeLockController({a},{now})
        test("Acquire failure") { !ac.tick(true)&&ac.safe&&ac.errors==1 }
        val b=Fake(); val bc=GpsWakeLockController({b},{now}); bc.tick(true); b.failAcquire=true; now+=60_000
        test("Renewal failure") { !bc.tick(true)&&bc.safe&&!b.held }
        val r=Fake(); val rc=GpsWakeLockController({r},{now}); rc.tick(true); r.failRelease=true
        val life=GpsObservationLifecycle()
        test("Release failure retained") { !rc.release()&&!rc.safe&&rc.releaseFailed }
        test("Block new modes") { life.retain(rc); !life.canStart() }
        test("Bounded retries") { repeat(8){life.retry()}; r.releases==4&&life.blocked }
        test("No renewal during cleanup") { !rc.tick(true)&&r.acquisitions==1 }
        test("Timeout not assumed") { now+=120_000; !life.retry()&&life.blocked }
        test("Confirmed external release") { r.held=false; life.retry()&&life.canStart() }
        val u=Fake(); val uc=GpsWakeLockController({u},{now}); uc.tick(true); u.failStatus=true; u.failRelease=true
        test("Unknown status blocks") { !uc.release(); life.retain(uc); !life.canStart() }
        test("Cannot replace unresolved owner") { val x=Fake(); val xc=GpsWakeLockController({x},{now}); xc.tick(true); x.failRelease=true; xc.release(); try { life.retain(xc); false } catch(e:IllegalStateException) { life.blocked } }
        test("Recovery after status failure") { u.failStatus=false; u.failRelease=false; life.retry()&&life.canStart() }
        test("New session independent") { val n=Fake(); val nc=GpsWakeLockController({n},{now}); nc.tick(true)&&!uc.tick(true)&&n.held&&nc.release() }
        return buildString { appendLine("GPS lifecycle checks: ${results.count{it.second}}/${results.size}"); results.forEach { appendLine("${if(it.second) "PASS" else "FAIL"}: ${it.first}") } }
    }
}
