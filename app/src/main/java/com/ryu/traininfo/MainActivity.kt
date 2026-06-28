package com.ryu.traininfo

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ryu.traininfo.ui.AppTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

// ─────────────────────────────────────────────────────────────────────────────
// 데이터 모델
// ─────────────────────────────────────────────────────────────────────────────

/** 역(이름 + 코레일 NTS 코드) */
data class Station(val name: String, val code: String)

/** 한 편성의 열차 운행/도착 정보 */
data class TrainArrival(
    val trainNo: String,
    val trainKind: String,
    val depStation: String,
    val arrStation: String,
    val depTime: String,        // depplandtime (yyyyMMddHHmmss 또는 HHmm)
    val arrTime: String,
    val charge: Int             // 운임(원), 0=미제공
) {
    val sortKey: Long
        get() = depTime.filter { it.isDigit() }.toLongOrNull() ?: Long.MAX_VALUE
}

/** UI 상태 */
sealed interface TrainState {
    data object Idle : TrainState
    data object Loading : TrainState
    data class Success(
        val dep: String,
        val arr: String,
        val date: String,         // yyyyMMdd
        val trains: List<TrainArrival>,
        val sample: Boolean
    ) : TrainState
    data class Empty(val message: String) : TrainState
    data class Error(val message: String) : TrainState
}

// data.go.kr 표준 JSON: { response: { header:{resultCode}, body:{ items:{ item:[...] } } } }
fun extractItems(root: JSONObject): List<JSONObject> {
    val body = root.optJSONObject("response")?.optJSONObject("body") ?: return emptyList()
    val itemsObj = body.opt("items") as? JSONObject ?: return emptyList()
    val out = ArrayList<JSONObject>()
    when (val item = itemsObj.opt("item")) {
        is JSONArray -> for (i in 0 until item.length()) item.optJSONObject(i)?.let { out.add(it) }
        is JSONObject -> out.add(item)
        else -> {}
    }
    return out
}

fun headerError(root: JSONObject): String? {
    val header = root.optJSONObject("response")?.optJSONObject("header") ?: return null
    val code = header.optString("resultCode")
    if (code.isNotEmpty() && code != "00") {
        return header.optString("resultMsg").ifBlank { "조회 오류 ($code)" }
    }
    return null
}

// ─────────────────────────────────────────────────────────────────────────────
// 키 없을 때(예시 모드) 보여줄 최소 역 + 폴백 역목록
// ─────────────────────────────────────────────────────────────────────────────
private val SAMPLE_STATIONS = listOf(
    Station("서울", "NAT010000"), Station("용산", "NAT010032"), Station("광명", "NAT010091"),
    Station("수원", "NAT020057"), Station("천안아산", "NAT080832"), Station("오송", "NAT080612"),
    Station("대전", "NAT011668"), Station("동대구", "NAT013271"), Station("부산", "NAT014445"),
    Station("익산", "NAT030057"), Station("광주송정", "NAT884756"), Station("목포", "NAT885459"),
    Station("전주", "NAT031857"), Station("여수EXPO", "NAT032157"), Station("청량리", "NAT130126"),
    Station("강릉", "NAT600014")
)

// ─────────────────────────────────────────────────────────────────────────────
// 역 목록 카탈로그 — API로 1회 로드해 캐시(이름→코드). 자동완성/코드변환에 사용.
// ─────────────────────────────────────────────────────────────────────────────
object StationCatalog {
    @Volatile
    var stations: List<Station> = emptyList()
        private set

    private const val PREF = "traininfo"
    private const val KEY = "stations_v2"

    private fun prefs(c: Context) = c.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    private fun loadCache(c: Context): Boolean {
        val raw = prefs(c).getString(KEY, null) ?: return false
        return try {
            val arr = JSONArray(raw)
            val list = ArrayList<Station>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                list.add(Station(o.getString("n"), o.getString("c")))
            }
            if (list.isNotEmpty()) { stations = list; true } else false
        } catch (e: Exception) { false }
    }

    private fun saveCache(c: Context) {
        val arr = JSONArray()
        stations.forEach { arr.put(JSONObject().put("n", it.name).put("c", it.code)) }
        prefs(c).edit().putString(KEY, arr.toString()).apply()
    }

    /** 캐시 없으면 API로 전체 역목록을 받아 캐시. true=API/캐시 성공, false=폴백 사용중 */
    suspend fun ensureLoaded(c: Context): Boolean = withContext(Dispatchers.IO) {
        if (stations.isNotEmpty()) return@withContext true
        if (loadCache(c)) return@withContext true
        val fetched = TrainRepository.fetchStations()
        if (fetched.isNotEmpty()) {
            stations = fetched.sortedBy { it.name }
            saveCache(c)
            true
        } else {
            stations = SAMPLE_STATIONS.sortedBy { it.name }   // 폴백(미캐시 → 다음에 재시도)
            false
        }
    }

    fun codeFor(name: String): String? {
        val n = name.trim()
        return stations.firstOrNull { it.name == n }?.code
            ?: stations.firstOrNull { it.name.removeSuffix("역") == n.removeSuffix("역") }?.code
    }

    fun search(q: String): List<Station> {
        val k = q.trim().removeSuffix("역")
        if (k.isBlank()) return emptyList()
        return stations.filter { it.name.contains(k) }
            .sortedBy { if (it.name.startsWith(k)) 0 else 1 }   // 시작 일치 우선
            .take(30)
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// 즐겨찾는 구간 (출발·도착 + 코드) — SharedPreferences 영구 저장
// ─────────────────────────────────────────────────────────────────────────────
data class FavRoute(val depName: String, val depCode: String, val arrName: String, val arrCode: String)

object RouteStore {
    private const val PREF = "traininfo"
    private const val KEY_FAV = "fav_routes"        // 즐겨찾기(영구)
    private const val KEY_RECENT = "recent_routes"  // 최근 조회(최대 3)
    private fun prefs(c: Context) = c.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    private fun parse(raw: String): List<FavRoute> {
        if (raw.isBlank()) return emptyList()
        return raw.split(";").mapNotNull {
            val p = it.split("|"); if (p.size >= 4) FavRoute(p[0], p[1], p[2], p[3]) else null
        }
    }

    private fun enc(list: List<FavRoute>): String =
        list.joinToString(";") { "${it.depName}|${it.depCode}|${it.arrName}|${it.arrCode}" }

    // ── 즐겨찾기 ──
    fun load(c: Context): List<FavRoute> = parse(prefs(c).getString(KEY_FAV, "") ?: "")

    /** 같은 구간(코드 기준)이면 해제, 없으면 추가(최신순, 최대 12). 반환=토글 후 등록 여부 */
    fun toggle(c: Context, r: FavRoute): Boolean {
        val cur = load(c).toMutableList()
        val idx = cur.indexOfFirst { it.depCode == r.depCode && it.arrCode == r.arrCode }
        val added: Boolean
        if (idx >= 0) { cur.removeAt(idx); added = false }
        else { cur.add(0, r); added = true }
        prefs(c).edit().putString(KEY_FAV, enc(cur.take(12))).apply()
        return added
    }

    fun isFav(c: Context, r: FavRoute): Boolean =
        load(c).any { it.depCode == r.depCode && it.arrCode == r.arrCode }

    // ── 최근 조회(최대 3, 중복 제거, 최신순) ──
    fun loadRecent(c: Context): List<FavRoute> = parse(prefs(c).getString(KEY_RECENT, "") ?: "")

    fun addRecent(c: Context, r: FavRoute) {
        val cur = loadRecent(c).toMutableList()
        cur.removeAll { it.depCode == r.depCode && it.arrCode == r.arrCode }
        cur.add(0, r)
        prefs(c).edit().putString(KEY_RECENT, enc(cur.take(3))).apply()
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// 데이터 소스: data.go.kr 한국철도공사 열차운행정보 (BuildConfig 키)
//   - 구간검색: getStrtpntAlocFndTrainInfo (출발코드+도착코드+날짜)
//   - 역목록:   getCtyCodeList + getCtyAcctoTrnStnList
// ─────────────────────────────────────────────────────────────────────────────
object TrainRepository {
    private const val BASE = "https://apis.data.go.kr/1613000/TrainInfo/"
    private const val THROTTLE_WINDOW_MS = 60_000L
    private const val MAX_CALLS_PER_WINDOW = 2

    private val callTimestamps = HashMap<String, ArrayDeque<Long>>()

    private val keyMissing: Boolean
        get() = BuildConfig.TRAIN_API_KEY.isBlank() || BuildConfig.TRAIN_API_KEY == "sample"

    private fun allow(key: String, nowMs: Long): Boolean {
        val q = callTimestamps.getOrPut(key) { ArrayDeque() }
        while (q.isNotEmpty() && nowMs - q.first() > THROTTLE_WINDOW_MS) q.removeFirst()
        return q.size < MAX_CALLS_PER_WINDOW
    }

    private fun record(key: String, nowMs: Long) {
        callTimestamps.getOrPut(key) { ArrayDeque() }.addLast(nowMs)
    }

    private fun httpGet(urlStr: String): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10000
            readTimeout = 12000
            instanceFollowRedirects = true
        }
        return try {
            val code = conn.responseCode
            (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() } ?: ""
        } finally {
            conn.disconnect()
        }
    }

    /** 전체 역목록(역목록 메타 — throttle 무관, 1회성). 실패 시 빈 리스트. */
    fun fetchStations(): List<Station> {
        if (keyMissing) return SAMPLE_STATIONS
        val key = BuildConfig.TRAIN_API_KEY
        // 1) 시도코드 목록
        val cities = try {
            val cityBody = httpGet(BASE + "GetCtyCodeList?serviceKey=$key&numOfRows=100&pageNo=1&_type=json")
            extractItems(JSONObject(cityBody)).mapNotNull {
                it.optString("citycode").ifBlank { it.optString("cityCode") }.ifBlank { null }
            }
        } catch (e: Exception) { emptyList() }
        if (cities.isEmpty()) return emptyList()
        // 2) 시도별 역목록 — 각 호출 독립 처리(하나 실패해도 나머지 유지), 사이 간격으로 초당제한 회피
        val out = LinkedHashMap<String, Station>()   // code → station (중복 제거)
        for (cc in cities) {
            try {
                val sBody = httpGet(BASE + "GetCtyAcctoTrainSttnList?serviceKey=$key&cityCode=$cc&numOfRows=500&pageNo=1&_type=json")
                extractItems(JSONObject(sBody)).forEach { o ->
                    val nm = o.optString("nodename").ifBlank { o.optString("nodeName") }
                    val cd = o.optString("nodeid").ifBlank { o.optString("nodeId") }
                    if (nm.isNotBlank() && cd.isNotBlank()) out[cd] = Station(nm.trim(), cd.trim())
                }
            } catch (e: Exception) { /* 이 시도만 건너뜀 */ }
            try { Thread.sleep(150) } catch (e: InterruptedException) {}
        }
        return out.values.toList()
    }

    /** 구간 열차 조회. force=true → throttle 무시. */
    suspend fun searchRoute(
        depName: String, depCode: String,
        arrName: String, arrCode: String,
        date: String, force: Boolean
    ): TrainState {
        val now = System.currentTimeMillis()
        if (keyMissing) {
            return TrainState.Success(depName, arrName, date, sampleTrains(depName, arrName), sample = true)
        }
        val cacheKey = "$depCode-$arrCode-$date"
        if (!force && !allow(cacheKey, now)) {
            return TrainState.Error("잠시 후 다시 시도해 주세요 (1분에 2회까지 조회).")
        }
        return withContext(Dispatchers.IO) {
            try {
                val url = BASE + "GetStrtpntAlocFndTrainInfo?serviceKey=${BuildConfig.TRAIN_API_KEY}" +
                    "&depPlaceId=$depCode&arrPlaceId=$arrCode&depPlandTime=$date" +
                    "&numOfRows=100&pageNo=1&_type=json"
                val body = httpGet(url)
                record(cacheKey, now)
                parseTrains(depName, arrName, date, body)
            } catch (e: Exception) {
                TrainState.Error("네트워크 오류: ${e.message ?: "연결 실패"}")
            }
        }
    }

    private fun parseTrains(dep: String, arr: String, date: String, body: String): TrainState {
        if (body.isBlank()) return TrainState.Error("빈 응답입니다.")
        val root = try { JSONObject(body) } catch (e: Exception) {
            return TrainState.Error("응답 형식 오류 (키/요청 확인 필요)")
        }
        headerError(root)?.let { return TrainState.Empty(it) }

        val items = extractItems(root)
        if (items.isEmpty()) return TrainState.Empty("'$dep → $arr' 해당 날짜 열차가 없습니다.")

        val trains = items.mapNotNull { o ->
            val no = o.optString("trainno").ifBlank { o.optString("trainNo") }
            val kind = o.optString("traingradename").ifBlank { o.optString("trainGradeName") }
            if (no.isBlank() && kind.isBlank()) return@mapNotNull null
            TrainArrival(
                trainNo = no,
                trainKind = kind.ifBlank { "열차" },
                depStation = o.optString("depplacename").ifBlank { dep },
                arrStation = o.optString("arrplacename").ifBlank { arr },
                depTime = o.optString("depplandtime").ifBlank { o.optString("depPlandTime") },
                arrTime = o.optString("arrplandtime").ifBlank { o.optString("arrPlandTime") },
                charge = o.optString("adultcharge").filter { it.isDigit() }.toIntOrNull() ?: 0
            )
        }.sortedBy { it.sortKey }

        if (trains.isEmpty()) return TrainState.Empty("출발 예정 열차가 없습니다.")
        return TrainState.Success(dep, arr, date, trains, sample = false)
    }

    private fun sampleTrains(dep: String, arr: String): List<TrainArrival> = listOf(
        TrainArrival("101", "KTX", dep, arr, "0805", "1045", 59800),
        TrainArrival("1003", "ITX-새마을", dep, arr, "0830", "1210", 42600),
        TrainArrival("1205", "무궁화호", dep, arr, "0852", "1320", 28600),
        TrainArrival("405", "KTX-이음", dep, arr, "0910", "1132", 47300),
        TrainArrival("1421", "무궁화호", dep, arr, "0945", "1418", 28600)
    )
}

// ─────────────────────────────────────────────────────────────────────────────
// Activity
// ─────────────────────────────────────────────────────────────────────────────

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            AppTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    TrainScreen()
                }
            }
        }
    }
}

private fun fmtTime(raw: String): String {
    if (raw.isBlank()) return "--:--"
    if (raw.contains(":")) return raw
    val d = raw.filter { it.isDigit() }
    return when {
        d.length >= 12 -> "${d.substring(8, 10)}:${d.substring(10, 12)}"   // yyyyMMddHHmmss
        d.length >= 4 -> "${d.substring(0, 2)}:${d.substring(2, 4)}"
        else -> raw
    }
}

/** 소요시간: depplandtime/arrplandtime(yyyyMMddHHmmss) 차이 → "2시간 40분" */
private fun durationText(dep: String, arr: String): String {
    return try {
        val d = dep.filter { it.isDigit() }
        val a = arr.filter { it.isDigit() }
        if (d.length < 14 || a.length < 14) return ""
        val f = SimpleDateFormat("yyyyMMddHHmmss", Locale.KOREA)
        val dt = f.parse(d)?.time ?: return ""
        val at = f.parse(a)?.time ?: return ""
        var min = ((at - dt) / 60000L).toInt()
        if (min < 0) min += 24 * 60
        val h = min / 60; val m = min % 60
        if (h > 0) "${h}시간 ${m}분" else "${m}분"
    } catch (e: Exception) { "" }
}

/** 열차종류 분류(필터용): KTX / ITX / 무궁화 / 기타 */
private fun kindCat(t: TrainArrival): String = when {
    t.trainKind.contains("KTX") || t.trainKind.contains("SRT") ||
        t.trainKind.contains("이음") || t.trainKind.contains("산천") -> "KTX"
    t.trainKind.contains("ITX") || t.trainKind.contains("새마을") -> "ITX"
    t.trainKind.contains("무궁화") -> "무궁화"
    else -> "기타"
}

private fun dateLabel(cal: Calendar): String =
    SimpleDateFormat("M/d(E)", Locale.KOREA).format(cal.time)

private fun yyyymmdd(cal: Calendar): String =
    SimpleDateFormat("yyyyMMdd", Locale.KOREA).format(cal.time)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TrainScreen() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current

    var depQ by remember { mutableStateOf("") }
    var depSel by remember { mutableStateOf("") }
    var arrQ by remember { mutableStateOf("") }
    var arrSel by remember { mutableStateOf("") }
    var dateCal by remember { mutableStateOf(Calendar.getInstance()) }
    var catReady by remember { mutableStateOf<Boolean?>(null) }     // null=로딩, true/false
    var state by remember { mutableStateOf<TrainState>(TrainState.Idle) }
    var loading by remember { mutableStateOf(false) }
    var favRoutes by remember { mutableStateOf(RouteStore.load(ctx)) }   // 즐겨찾는 구간
    var recents by remember { mutableStateOf(RouteStore.loadRecent(ctx)) } // 최근 조회(최대 3)
    var favOpen by remember { mutableStateOf(false) }                   // 즐겨찾기 목록 펼침
    var filter by remember { mutableStateOf("전체") }                    // 열차종류 필터
    var searched by remember { mutableStateOf<FavRoute?>(null) }         // 방금 조회한 구간(★용)

    // 최초: 역 목록 확보(API→캐시, 실패 시 폴백)
    LaunchedEffect(Unit) {
        catReady = StationCatalog.ensureLoaded(ctx)
    }

    fun doSearch(depName: String, depCode: String, arrName: String, arrCode: String) {
        if (loading) return
        val r = FavRoute(depName, depCode, arrName, arrCode)
        searched = r
        RouteStore.addRecent(ctx, r); recents = RouteStore.loadRecent(ctx)
        filter = "전체"
        loading = true
        state = TrainState.Loading
        focus.clearFocus()
        scope.launch {
            state = TrainRepository.searchRoute(depName, depCode, arrName, arrCode, yyyymmdd(dateCal), force = true)
            loading = false
        }
    }

    fun runSearch() {
        val depName = depSel.ifBlank { depQ }.trim()
        val arrName = arrSel.ifBlank { arrQ }.trim()
        val dc = StationCatalog.codeFor(depName)
        val ac = StationCatalog.codeFor(arrName)
        if (dc == null || ac == null) { state = TrainState.Empty("역 목록을 다 못 불러왔어요. 자동완성에 안 뜨면 잠시 후 다시 시도해주세요."); return }
        if (dc == ac) { state = TrainState.Empty("출발역과 도착역이 같아요."); return }
        doSearch(depName, dc, arrName, ac)
    }

    fun openFavRoute(r: FavRoute) {
        depQ = r.depName; depSel = r.depName
        arrQ = r.arrName; arrSel = r.arrName
        doSearch(r.depName, r.depCode, r.arrName, r.arrCode)
    }

    Column(Modifier.fillMaxSize()) {
        // 헤더
        Column(
            Modifier.fillMaxWidth()
                .background(MaterialTheme.colorScheme.primary)
                .padding(16.dp, 14.dp, 16.dp, 12.dp)
        ) {
            Text("기차 나우", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text(
                "출발·도착역과 날짜로 열차 시간표 조회 (KTX·ITX·무궁화)",
                color = Color.White.copy(alpha = 0.85f), fontSize = 11.sp,
                modifier = Modifier.padding(top = 2.dp)
            )
        }

        // 입력 영역(스크롤 밖 고정) — 자동완성/날짜
        Column(Modifier.fillMaxWidth().padding(12.dp, 10.dp, 12.dp, 4.dp)) {
            // 출발역
            OutlinedTextField(
                value = depQ,
                onValueChange = { depQ = it; depSel = "" },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("출발역 (예: 서울)") },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { focus.clearFocus() })
            )
            if (depSel.isBlank() && depQ.isNotBlank()) {
                Column(
                    Modifier.fillMaxWidth().heightIn(max = 200.dp).verticalScroll(rememberScrollState())
                ) {
                    StationCatalog.search(depQ).forEach { st ->
                        Text(
                            st.name, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.fillMaxWidth()
                                .clickable { depQ = st.name; depSel = st.name; focus.clearFocus() }
                                .padding(vertical = 8.dp, horizontal = 8.dp)
                        )
                    }
                }
            }

            Spacer(Modifier.height(6.dp))

            // 도착역 + 스왑
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = arrQ,
                    onValueChange = { arrQ = it; arrSel = "" },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("도착역 (예: 부산)") },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { focus.clearFocus() })
                )
                Spacer(Modifier.width(6.dp))
                Box(
                    Modifier.background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(10.dp))
                        .clickable {
                            val q = depQ; val s = depSel
                            depQ = arrQ; depSel = arrSel
                            arrQ = q; arrSel = s
                        }
                        .padding(horizontal = 12.dp, vertical = 12.dp)
                ) { Text("⇅", fontSize = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            if (arrSel.isBlank() && arrQ.isNotBlank()) {
                Column(
                    Modifier.fillMaxWidth().heightIn(max = 200.dp).verticalScroll(rememberScrollState())
                ) {
                    StationCatalog.search(arrQ).forEach { st ->
                        Text(
                            st.name, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.fillMaxWidth()
                                .clickable { arrQ = st.name; arrSel = st.name; focus.clearFocus() }
                                .padding(vertical = 8.dp, horizontal = 8.dp)
                        )
                    }
                }
            }

            Spacer(Modifier.height(8.dp))

            // 날짜 스텝퍼 + 조회
            Row(verticalAlignment = Alignment.CenterVertically) {
                val today = Calendar.getInstance().apply {
                    set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
                }
                Box(
                    Modifier.background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(10.dp))
                        .clickable {
                            val c = dateCal.clone() as Calendar
                            c.add(Calendar.DAY_OF_MONTH, -1)
                            if (!c.before(today)) dateCal = c
                        }
                        .padding(horizontal = 14.dp, vertical = 10.dp)
                ) { Text("◀", color = MaterialTheme.colorScheme.onSurfaceVariant) }
                Text(
                    dateLabel(dateCal),
                    fontSize = 15.sp, fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                )
                Box(
                    Modifier.background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(10.dp))
                        .clickable {
                            val c = dateCal.clone() as Calendar
                            c.add(Calendar.DAY_OF_MONTH, 1); dateCal = c
                        }
                        .padding(horizontal = 14.dp, vertical = 10.dp)
                ) { Text("▶", color = MaterialTheme.colorScheme.onSurfaceVariant) }
                Spacer(Modifier.width(8.dp))
                Box(
                    Modifier.background(MaterialTheme.colorScheme.primary, RoundedCornerShape(10.dp))
                        .clickable { runSearch() }
                        .padding(horizontal = 20.dp, vertical = 11.dp)
                ) { Text("조회", color = Color.White, fontWeight = FontWeight.Bold) }
            }

            val stnCount = StationCatalog.stations.size
            Text(
                when (catReady) {
                    null -> "역 목록 불러오는 중…"
                    true -> "전국 역 ${stnCount}개 로드됨"
                    else -> "역 ${stnCount}개 (일부 못 불러옴 · 조회 시 자동 재시도)"
                },
                color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 10.sp,
                modifier = Modifier.padding(top = 6.dp)
            )
        }

        // 최근 조회 칩 (최대 3)
        if (recents.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(12.dp, 2.dp, 12.dp, 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("최근", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(end = 6.dp))
                recents.forEach { r ->
                    Box(
                        Modifier.padding(end = 8.dp)
                            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(50))
                            .clickable { openFavRoute(r) }
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text("${r.depName}→${r.arrName}", fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurface, maxLines = 1)
                    }
                }
            }
        }

        // 즐겨찾기 — 따로 펼쳐지는 목록
        if (favRoutes.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth()
                    .padding(12.dp, 6.dp, 12.dp, 4.dp)
                    .clickable { favOpen = !favOpen }
                    .padding(8.dp, 8.dp, 10.dp, 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("★", fontSize = 18.sp, color = Color(0xFFFFC107), modifier = Modifier.padding(end = 8.dp))
                Text("즐겨찾기", fontSize = 17.sp, fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface)
                Text(" ${favRoutes.size}", fontSize = 15.sp, fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
                Text(if (favOpen) "▴" else "▾", fontSize = 16.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (favOpen) {
                Column(
                    Modifier.fillMaxWidth().heightIn(max = 180.dp).verticalScroll(rememberScrollState())
                        .padding(horizontal = 14.dp)
                ) {
                    favRoutes.forEach { r ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("${r.depName} → ${r.arrName}", fontSize = 14.sp,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f)
                                    .clickable { favOpen = false; openFavRoute(r) }
                                    .padding(vertical = 8.dp))
                            Text("✕", fontSize = 15.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .clickable { RouteStore.toggle(ctx, r); favRoutes = RouteStore.load(ctx) }
                                    .padding(horizontal = 10.dp, vertical = 8.dp))
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(4.dp))

        // 결과
        Box(Modifier.fillMaxSize()) {
            when (val s = state) {
                is TrainState.Idle ->
                    CenterHint(if (catReady == null) "역 목록 불러오는 중…" else "출발·도착역을 고르고 조회를 누르세요.")
                is TrainState.Loading ->
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                    }
                is TrainState.Empty -> CenterHint(s.message)
                is TrainState.Error -> CenterHint(s.message)
                is TrainState.Success -> Column(Modifier.fillMaxSize()) {
                    Row(
                        Modifier.fillMaxWidth().padding(16.dp, 0.dp, 12.dp, 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "${s.dep} → ${s.arr} · ${fmtDateK(s.date)}" + if (s.sample) " (예시)" else "",
                            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                        // 이 구간 즐겨찾기 ★ (저장/해제)
                        searched?.let { sr ->
                            val isFav = favRoutes.any { it.depCode == sr.depCode && it.arrCode == sr.arrCode }
                            Text(
                                if (isFav) "★" else "☆",
                                fontSize = 20.sp,
                                color = if (isFav) Color(0xFFFFC107) else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .clickable { RouteStore.toggle(ctx, sr); favRoutes = RouteStore.load(ctx) }
                                    .padding(horizontal = 6.dp)
                            )
                        }
                        Text("${s.trains.size}편", fontSize = 12.sp, fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary)
                    }
                    if (s.sample) {
                        InfoBanner(
                            "API 키 미설정 — 예시 데이터입니다. data.go.kr 한국철도공사 열차운행정보 키를 " +
                                "local.properties 의 TRAIN_API_KEY 에 넣으면 실시간 시간표가 표시됩니다.",
                            Color(0xFF3A2F00), Color(0xFFFFD466)
                        )
                    }
                    // 열차종류 필터
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(16.dp, 2.dp, 12.dp, 6.dp)
                    ) {
                        listOf("전체", "KTX", "ITX", "무궁화").forEach { f ->
                            val on = filter == f
                            Box(
                                Modifier.padding(end = 8.dp)
                                    .background(
                                        if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                                        RoundedCornerShape(50)
                                    )
                                    .clickable { filter = f }
                                    .padding(horizontal = 14.dp, vertical = 6.dp)
                            ) {
                                Text(f, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                                    color = if (on) Color.White else MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    val shown = if (filter == "전체") s.trains else s.trains.filter { kindCat(it) == filter }
                    if (shown.isEmpty()) CenterHint("'$filter' 열차가 없어요.")
                    else TrainList(shown)
                }
            }
        }
    }
}

private fun fmtDateK(yyyymmdd: String): String {
    if (yyyymmdd.length < 8) return yyyymmdd
    return "${yyyymmdd.substring(4, 6).trimStart('0')}/${yyyymmdd.substring(6, 8).trimStart('0')}"
}

@Composable
private fun InfoBanner(text: String, bg: Color, fg: Color) {
    Box(
        Modifier.fillMaxWidth().padding(12.dp, 4.dp, 12.dp, 4.dp)
            .background(bg, RoundedCornerShape(10.dp)).padding(12.dp, 8.dp)
    ) { Text(text, color = fg, fontSize = 12.sp) }
}

@Composable
private fun CenterHint(text: String) {
    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Text(
            text, color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 14.sp, fontWeight = FontWeight.Medium,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center
        )
    }
}

@Composable
private fun TrainList(trains: List<TrainArrival>) {
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp, 4.dp, 12.dp, 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) { items(trains) { t -> TrainCard(t) } }
}

private fun kindColor(t: TrainArrival): Color = when {
    t.trainKind.contains("KTX") || t.trainKind.contains("SRT") -> Color(0xFF1B6CC4)
    t.trainKind.contains("이음") || t.trainKind.contains("산천") -> Color(0xFF0E8E8E)
    t.trainKind.contains("새마을") || t.trainKind.contains("ITX") -> Color(0xFF8A5A1B)
    t.trainKind.contains("무궁화") -> Color(0xFF2E7D5B)
    else -> Color(0xFF555E70)
}

@Composable
private fun TrainCard(t: TrainArrival) {
    val badge = kindColor(t)
    Card(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.background(badge, RoundedCornerShape(8.dp)).padding(horizontal = 9.dp, vertical = 4.dp)
                ) { Text(t.trainKind, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1) }
                Spacer(Modifier.width(8.dp))
                Text("${t.trainNo.trimStart('0').ifEmpty { t.trainNo }}열차",
                    fontSize = 14.sp, fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface)
                Spacer(Modifier.weight(1f))
                if (t.charge > 0) {
                    Text("%,d원".format(t.charge), fontSize = 13.sp, fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary)
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                StationTime(t.depStation, fmtTime(t.depTime), "출발")
                Column(
                    Modifier.weight(1f).padding(horizontal = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text("›››", color = badge, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    val dur = durationText(t.depTime, t.arrTime)
                    if (dur.isNotBlank()) {
                        Spacer(Modifier.height(2.dp))
                        Text(dur, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    }
                }
                StationTime(t.arrStation.ifBlank { "종착" }, fmtTime(t.arrTime), "도착", end = true)
            }
        }
    }
}

@Composable
private fun StationTime(station: String, time: String, label: String, end: Boolean = false) {
    Column(horizontalAlignment = if (end) Alignment.End else Alignment.Start) {
        Text(label, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(station, fontSize = 14.sp, fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(time, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
    }
}
