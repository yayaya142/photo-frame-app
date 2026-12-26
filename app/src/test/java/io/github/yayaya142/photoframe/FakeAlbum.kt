package io.github.yayaya142.photoframe

import io.github.yayaya142.photoframe.google.AlbumUnavailableException
import io.github.yayaya142.photoframe.google.Http
import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject

/** Builds invented pages in the shape Google uses. No real album appears in this repository. */
object FakeAlbum {
    const val ID = "AF1QipFakeAlbumId_000000000000000000000000000"
    const val KEY = "RmFrZUtleQ"
    const val LINK = "https://photos.app.goo.gl/FakeLink1234567"

    fun url(i: Int) = "https://lh3.googleusercontent.com/pw/AP1Gcz" + "Fake_$i".padEnd(70, 'x')
    fun id(i: Int) = "AF1QipItem_$i"

    fun item(i: Int, video: Boolean = false): JSONArray = JSONArray()
        .put(id(i)).put(JSONArray().put(url(i)).put(if (i % 3 == 0) 3000 else 4000).put(if (i % 3 == 0) 4000 else 3000))
        .put(1_500_000_000_000L + i * 86_400_000L).put("dedup$i").put(7_200_000).put(1_500_000_000_000L)
        .put(JSONArray()).put(JSONArray()).put(2)
        .put(JSONObject().put("15", 1).apply { if (video) put("76647426", JSONArray().put(12)) })

    fun info(count: Int, title: String = "Family “album”; [x] });"): JSONArray {
        val a = JSONArray()
        for (i in 0..42) a.put(JSONObject.NULL)
        return a.put(0, ID).put(1, title).put(19, KEY).put(21, count)
    }

    fun data(items: List<JSONArray>, token: String?, count: Int): JSONArray =
        JSONArray().put(JSONObject.NULL).put(JSONArray(items)).put(token ?: "").put(info(count)).put(JSONObject.NULL).put(JSONArray())

    fun html(data: JSONArray, wrap: (String) -> String = ::wrap2023) =
        "<!doctype html><html><head><meta property=\"og:title\" content=\"Family\"></head><body>" +
            "<script>AF_initDataCallback({key: 'ds:0', hash: '1', data:[\"user\",[[1,2]]], sideChannel: {}});</script>" +
            "<script nonce=\"x\">" + wrap(data.toString()) + "</script><script>var a = [[1]];</script></body></html>"

    fun wrap2023(d: String) = "AF_initDataCallback({key: 'ds:1', hash: '2', data:$d, sideChannel: {}});"
    fun wrapAug2020(d: String) = "AF_initDataCallback({key: 'ds:1', isError:  false , hash: '2', data:$d});"
    fun wrapJun2020(d: String) = "AF_initDataCallback({key: 'ds:1', isError:  false , hash: '2', data:function(){return $d}});"
    fun wrapOtherKey(d: String) = "AF_initDataCallback({key: 'ds:7', hash: '2', data:$d, sideChannel: {}});"
    fun wrapJson(d: String) = "AF_initDataCallback({\"key\":\"ds:1\",\"data\": $d});"
    fun wrapUnknown(d: String) = "window.__newLoader(\"album\", {payload: $d});"
    fun wrapNested(d: String) = "AF_initDataCallback({key: 'ds:1', data:[null,[$d]], sideChannel: {}});"

    fun continuation(items: List<JSONArray>, token: String?, count: Int): String {
        val row = JSONArray().put("wrb.fr").put("snAcKc").put(data(items, token, count).toString()).put(JSONObject.NULL).put("generic")
        return ")]}'\n\n1234\n" + JSONArray().put(row).put(JSONArray().put("di").put(15)) + "\n25\n[[\"e\",4,null,null,1]]\n"
    }
}

/** Serves [total] items in pages, and can misbehave in the ways Google might. */
class FakeHttp(var total: Int, val pageSize: Int = 300) : Http {
    var items: List<Int> = (0 until total).toList()
    var videos: Set<Int> = emptySet()
    var reported: Int? = null
    var failPageAt = -1
    var failures = Int.MAX_VALUE
    var repeatToken = false
    var status = 200
    var offline = false
    var html: String? = null
    var requests = 0

    override fun get(url: String): Pair<String, String> {
        requests++
        if (offline) throw IOException("offline")
        if (status != 200) throw AlbumUnavailableException(status)
        val page = html ?: FakeAlbum.html(FakeAlbum.data(slice(0), token(1), reported ?: items.size))
        return "https://photos.google.com/share/${FakeAlbum.ID}?key=${FakeAlbum.KEY}" to page
    }

    override fun postForm(url: String, field: String, value: String): String {
        requests++
        val args = JSONArray(JSONArray(value).getJSONArray(0).getJSONArray(0).getString(1))
        check(args.getString(0) == FakeAlbum.ID && args.getString(3) == FakeAlbum.KEY)
        val page = args.getString(1).removePrefix("token").toInt()
        if (page == failPageAt && failures-- > 0) throw IOException("cut")
        return FakeAlbum.continuation(slice(page), if (repeatToken) "token$page" else token(page + 1), items.size)
    }

    private fun slice(page: Int) = items.drop(page * pageSize).take(pageSize).map { FakeAlbum.item(it, it in videos) }
    private fun token(page: Int) = if (page * pageSize < items.size) "token$page" else null
}
