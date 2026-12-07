package jp.vwe.editor

import android.content.Context

/**
 * Sample databases bundled with the app (spec item
 * 121): installed the first time the card DB screen
 * opens, so the field types and the moves (search,
 * sort, card view, formulas, links) can be learned by
 * touching real data. Five small databases:
 *
 *   読書記録    date / choice / multiline fields
 *   買い物と在庫  number fields and a formula （小計）
 *   用語集      a plain glossary (stored as JSON)
 *   作者・作品   a link field and a reference field
 *               between the two
 *
 * Installed once (a settings flag); if the user
 * deletes a sample it is NOT installed again. The
 * samples carry fixed ids, so a half-finished install
 * never duplicates one.
 */
object CardDbSamples {

    private const val FLAG = "carddb_samples_v2"

    private class Sample(
        val id: String,
        val name: String,
        val format: String,
        val fields: List<CardDbStore.Field>,
        val records: List<List<String>>
    )

    private fun f(name: String, type: String) = CardDbStore.Field(name, type)

    private fun choice(name: String, vararg options: String) =
        CardDbStore.Field(name, "choice", options.toMutableList())

    private val samples: List<Sample> = listOf(
        Sample(
            "sample_reading", "サンプル：読書記録", "csv",
            listOf(
                f("書名", "text"),
                f("著者", "text"),
                f("読了日", "date"),
                choice("媒体", "紙", "電子書籍", "図書館"),
                choice("評価", "★5", "★4", "★3", "★2", "★1"),
                f("メモ", "multiline")
            ),
            listOf(
                listOf("こころ", "夏目漱石", "2026-09-12", "紙", "★5", "上中下の構成。下の「先生の手記」が重い。"),
                listOf("銀河鉄道の夜", "宮沢賢治", "2026-09-28", "電子書籍", "★5", "ジョバンニとカムパネルラの旅。"),
                listOf("人間失格", "太宰治", "2026-10-03", "紙", "★4", "手記三編の告白体。"),
                listOf("羅生門", "芥川龍之介", "2026-10-19", "図書館", "★4", "短編。「鼻」「芋粥」も併録の文庫で読んだ。"),
                listOf("雪国", "川端康成", "2026-11-02", "紙", "★5", "冒頭の一文で知られる。"),
                listOf("舞姫", "森鷗外", "2026-11-15", "電子書籍", "★3", "文語体。豊太郎とエリスの話。"),
                listOf("山月記", "中島敦", "2026-11-21", "紙", "★4", "李徴の虎化。短くて密度が高い。")
            )
        ),
        Sample(
            "sample_stock", "サンプル：買い物と在庫", "csv",
            listOf(
                f("品名", "text"),
                f("単価", "number"),
                f("数量", "number"),
                CardDbStore.Field("小計", "formula", formula = "[単価]*[数量]"),
                choice("置き場所", "書斎", "居間", "倉庫")
            ),
            listOf(
                listOf("A5ノート（5冊組）", "880", "3", "", "書斎"),
                listOf("万年筆インク（黒）", "1320", "2", "", "書斎"),
                listOf("付箋紙", "330", "6", "", "書斎"),
                listOf("単3電池（8本）", "598", "4", "", "倉庫"),
                listOf("コピー用紙A4（500枚）", "495", "5", "", "倉庫"),
                listOf("ブックスタンド", "2480", "1", "", "居間")
            )
        ),
        Sample(
            "sample_terms", "サンプル：用語集", "json",
            listOf(
                f("用語", "text"),
                f("読み", "text"),
                f("意味", "multiline"),
                choice("分野", "出版", "文学", "歴史", "科学")
            ),
            listOf(
                listOf("推敲", "すいこう", "文章を何度も練り直すこと。", "出版"),
                listOf("校正", "こうせい", "誤字や誤りを原稿と照らして正すこと。", "出版"),
                listOf("ゲラ", "げら", "校正刷りのこと。", "出版"),
                listOf("割付", "わりつけ", "文字や図版の配置を決めること。", "出版"),
                listOf("柱", "はしら", "ページの上部などに置く、書名や章名の見出し。", "出版"),
                listOf("ノンブル", "のんぶる", "ページ番号のこと。", "出版"),
                listOf("判型", "はんがた", "本の大きさの規格。四六判、文庫判など。", "出版"),
                listOf("奥付", "おくづけ", "巻末に書名・著者・発行所などを記した部分。", "出版")
            )
        ),
        Sample(
            "sample_authors", "サンプル：作者", "csv",
            listOf(
                f("名前", "text"),
                f("生年", "number"),
                f("没年", "number")
            ),
            listOf(
                listOf("夏目漱石", "1867", "1916"),
                listOf("宮沢賢治", "1896", "1933"),
                listOf("太宰治", "1909", "1948"),
                listOf("芥川龍之介", "1892", "1927"),
                listOf("川端康成", "1899", "1972"),
                listOf("森鷗外", "1862", "1922"),
                listOf("中島敦", "1909", "1942")
            )
        ),
        Sample(
            "sample_works", "サンプル：作品", "csv",
            listOf(
                f("題名", "text"),
                CardDbStore.Field(
                    "作者", "link",
                    linkDb = "sample_authors", linkKeyField = 0,
                    linkKeyName = "名前"
                ),
                CardDbStore.Field(
                    "作者の没年", "ref",
                    refLinkField = "作者", refField = 2,
                    refFieldName = "没年"
                )
            ),
            listOf(
                listOf("こころ", "夏目漱石", ""),
                listOf("銀河鉄道の夜", "宮沢賢治", ""),
                listOf("人間失格", "太宰治", ""),
                listOf("羅生門", "芥川龍之介", ""),
                listOf("雪国", "川端康成", ""),
                listOf("舞姫", "森鷗外", ""),
                listOf("山月記", "中島敦", "")
            )
        )
    )

    /** Install any missing samples, once. The flag is
     *  set only when the samples are confirmed afterwards:
     *  registry entry AND records present. The first version
     *  set it even when writing had failed, which could leave
     *  the samples silently absent for good (reported
     *  2026-11-27); item 124 made the flag wait for the
     *  registry re-read, and item 125 also requires the
     *  records, because a failure after the registry save
     *  would otherwise leave a listed-but-empty sample and
     *  the retry would see it as already installed. A failed
     *  install is retried on the next open instead. */
    fun ensureInstalled(context: Context) {
        val prefs = Prefs.get(context)
        if (prefs.getBoolean(FLAG, false)) return
        var allIn = false
        try {
            val dbs = CardDbStore.loadRegistry(context)
            // A sample counts as missing when its registry
            // entry is absent OR its records are absent/empty:
            // the second case is a half-finished install whose
            // registry was already saved.
            val missing = samples.filter { s ->
                dbs.none { it.id == s.id } ||
                    CardDbStore.loadRecords(context, s.id).isEmpty() ||
                    CardDbStore.loadSchema(context, s.id).isEmpty()
            }
            if (missing.isNotEmpty()) {
                for (s in missing) {
                    if (dbs.none { it.id == s.id }) {
                        dbs.add(CardDbStore.DbInfo(s.id, s.name, s.format))
                    }
                }
                // The registry goes first: saving records
                // looks the format up in it.
                CardDbStore.saveRegistry(context, dbs)
                for (s in missing) {
                    CardDbStore.saveSchema(context, s.id, s.fields)
                    CardDbStore.saveRecords(
                        context, s.id, s.fields,
                        s.records.map { it.toMutableList() }
                    )
                }
            }
            val now = CardDbStore.loadRegistry(context)
            allIn = samples.all { s ->
                now.any { it.id == s.id } &&
                    CardDbStore.loadRecords(context, s.id).isNotEmpty() &&
                    CardDbStore.loadSchema(context, s.id).isNotEmpty()
            }
        } catch (e: Exception) {
        }
        if (allIn) prefs.edit().putBoolean(FLAG, true).apply()
    }
}
