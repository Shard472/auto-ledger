package com.dsh.autoledger;

import android.view.*;
import android.widget.*;
import java.util.List;
import java.util.Locale;

/** Charts and ranking for one statistics page. Changes to data recreate the page. */
final class StatsCharts {
    private final MainActivity host;
    private final Db db;
    private final int statsPeriod;
    private final long from, to;
    private MerchantRanker.Result merchantRank;
    private TrendSeries trend;

    StatsCharts(MainActivity host, Db db, int period, long from, long to) {
        this.host = host;
        this.db = db;
        this.statsPeriod = period;
        this.from = from;
        this.to = to;
    }

    void render(LinearLayout col, int statsTab) {
        col.removeAllViews();
        if (statsTab == 2) {
            statsTrendCard(col);
            return;
        }
        statsCategoryCard(col, statsTab);
        LinearLayout ranking = new LinearLayout(host);
        ranking.setOrientation(LinearLayout.VERTICAL);
        col.addView(ranking, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        refreshRanking(ranking, statsTab);
    }

    private void refreshRanking(LinearLayout col, int kind) {
        col.removeAllViews();
        statsRankingCard(col, kind);
    }

    private int statsColor(int index) {
        int[] colors = {Ui.BLUE, Ui.PRIMARY, Ui.GOLD, 0xFF8FC1F4, 0xFF9A8EDB,
                0xFF6FBEC7, 0xFFB7D6FA, 0xFFE6A15C};
        return colors[index % colors.length];
    }

    private void statsCategoryCard(LinearLayout col, int kind) {
        List<Object[]> cats = db.categoryTotals(from, to, kind);
        if (cats.isEmpty()) {
            addEmptyBox(col, kind == 0 ? "这段时间还没有支出记录" : "这段时间还没有收入记录");
            return;
        }
        long total = 0;
        for (Object[] o : cats) total += ((Long) o[1]).longValue();
        LinearLayout chart = host.card();
        Ui.pad(chart, host, 16, 16, 16, 4);

        FrameLayout ring = new FrameLayout(host);
        LinearLayout.LayoutParams rlp = Ui.mp(host, ViewGroup.LayoutParams.MATCH_PARENT, host.dp(178));
        ring.setLayoutParams(rlp);
        long[] values = new long[cats.size()];
        int[] colors = new int[cats.size()];
        for (int i = 0; i < cats.size(); i++) {
            values[i] = ((Long) cats.get(i)[1]).longValue();
            colors[i] = statsColor(i);
        }
        DonutView donut = new DonutView(host);
        donut.setData(values, colors);
        donut.setContentDescription(kind == 0 ? "支出分类环形图" : "收入分类环形图");
        FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(host.dp(172), host.dp(172), Gravity.CENTER);
        ring.addView(donut, dlp);
        LinearLayout center = new LinearLayout(host);
        center.setOrientation(LinearLayout.VERTICAL);
        center.setGravity(Gravity.CENTER);
        center.addView(Ui.tv(host, "共", 12, Ui.SUB, false));
        center.addView(Ui.tv(host, Ui.money(total), 16, Ui.TEXT, true));
        ring.addView(center, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));
        chart.addView(ring);

        for (int i = 0; i < cats.size(); i++) {
            final String name = (String) cats.get(i)[0];
            final long value = values[i];
            final int colorIndex = i;
            final int color = colors[i];
            final int finalKind = kind;
            LinearLayout row = new LinearLayout(host);
            row.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams rowlp = Ui.mp(host, ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            rowlp.topMargin = host.dp(12);
            row.setLayoutParams(rowlp);
            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    host.openDetailsFromStats(name, finalKind);
                }
            });

            LinearLayout top = new LinearLayout(host);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);
            View dot = new View(host);
            dot.setBackground(Ui.round(host, color, 4));
            LinearLayout.LayoutParams dotlp = new LinearLayout.LayoutParams(host.dp(8), host.dp(8));
            dotlp.rightMargin = host.dp(8);
            top.addView(dot, dotlp);
            TextView label = Ui.tv(host, name, 13, Ui.TEXT, false);
            label.setLayoutParams(new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            top.addView(label);
            top.addView(Ui.tv(host, Ui.money(value), 13, Ui.TEXT, true));
            TextView pct = Ui.tv(host, Math.round(value * 100.0 / total) + "%", 11, Ui.SUB, false);
            Ui.pad(pct, host, 8, 0, 0, 0);
            top.addView(pct);
            row.addView(top);

            LinearLayout bar = new LinearLayout(host);
            bar.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams blp = Ui.mp(host, ViewGroup.LayoutParams.MATCH_PARENT, host.dp(7));
            blp.topMargin = host.dp(6);
            View used = new View(host);
            used.setBackground(Ui.round(host, color, 3));
            used.setLayoutParams(new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.MATCH_PARENT, value));
            bar.addView(used);
            if (total - value > 0) {
                View rest = new View(host);
                rest.setBackground(Ui.round(host, Ui.LINE, 3));
                rest.setLayoutParams(new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.MATCH_PARENT, total - value));
                bar.addView(rest);
            }
            row.addView(bar, blp);
            chart.addView(row);
        }
        col.addView(chart);
    }

    private void statsRankingCard(LinearLayout col, int kind) {
        if (kind == 0) {
            if (merchantRank == null) merchantRank = MerchantRanker.expense(db.listRange(from, to), from, to);
            final MerchantRanker.Result rank = merchantRank;
            if (rank.merchants.isEmpty() && rank.blank == null) return;
            LinearLayout card = host.card();
            LinearLayout head = new LinearLayout(host);
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);
            Ui.pad(head, host, 16, 12, 8, 2);
            TextView title = Ui.tv(host, "商户支出排行", 15, Ui.TEXT, true);
            title.setLayoutParams(new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            head.addView(title);
            final int merchants = rank.merchants.size();
            if (merchants > 5) {
                TextView all = host.linkButton(host.statsMerchantExpanded
                        ? "收起" : "查看全部（共 " + merchants + " 家）");
                all.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        host.statsMerchantExpanded = !host.statsMerchantExpanded;
                        refreshRanking(col, kind);
                    }
                });
                head.addView(all);
            }
            card.addView(head);
            int n = host.statsMerchantExpanded ? merchants : Math.min(5, merchants);
            for (int i = 0; i < n; i++) {
                final MerchantRanker.Entry e = rank.merchants.get(i);
                addStatsMerchantRow(card, i + 1, e, false);
            }
            if (rank.blank != null) addStatsMerchantRow(card, 0, rank.blank, true);
            col.addView(card);
            return;
        }

        final java.util.List<Txn> rows = new java.util.ArrayList<Txn>();
        for (Txn t : db.listRange(from, to)) if (t.kind == kind) rows.add(t);
        if (rows.isEmpty()) return;
        java.util.Collections.sort(rows, new java.util.Comparator<Txn>() {
            @Override
            public int compare(Txn a, Txn b) {
                if (a.cents == b.cents) return Long.compare(b.ts, a.ts);
                return Long.compare(b.cents, a.cents);
            }
        });
        LinearLayout rank = host.card();
        LinearLayout head = new LinearLayout(host);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        Ui.pad(head, host, 16, 12, 8, 2);
        TextView title = Ui.tv(host, "收入排行", 15, Ui.TEXT, true);
        title.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(title);
        final int total = rows.size();
        if (total > 5) {
            TextView all = host.linkButton(host.statsIncomeExpanded
                    ? "收起" : "查看全部（共 " + total + " 笔）");
            all.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    host.statsIncomeExpanded = !host.statsIncomeExpanded;
                    refreshRanking(col, kind);
                }
            });
            head.addView(all);
        }
        rank.addView(head);
        int n = host.statsIncomeExpanded ? total : Math.min(5, total);
        for (int i = 0; i < n; i++) {
            final Txn t = rows.get(i);
            LinearLayout row = new LinearLayout(host);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            Ui.pad(row, host, 16, 9, 16, 9);
            TextView no = Ui.tv(host, String.format(Locale.US, "%02d", i + 1), 12, Ui.SUB, false);
            no.setMinWidth(host.dp(32));
            row.addView(no);
            String name = !t.merchant.isEmpty() ? t.merchant
                    : (!t.note.isEmpty() ? t.note : t.category);
            TextView nm = Ui.tv(host, name, 14, Ui.TEXT, false);
            nm.setSingleLine(true);
            nm.setEllipsize(android.text.TextUtils.TruncateAt.END);
            nm.setLayoutParams(new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            row.addView(nm);
            row.addView(Ui.tv(host, Ui.money(t.cents), 14, Ui.TEXT, true));
            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    host.showEntry(t);
                }
            });
            rank.addView(row);
        }
        col.addView(rank);
    }

    private void addStatsMerchantRow(LinearLayout card, int rankNo,
                                     final MerchantRanker.Entry e, final boolean blank) {
        LinearLayout row = new LinearLayout(host);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        Ui.pad(row, host, 16, 9, 16, 9);
        if (blank) {
            View spacer = new View(host);
            spacer.setLayoutParams(new LinearLayout.LayoutParams(host.dp(32), 1));
            row.addView(spacer);
        } else {
            TextView no = Ui.tv(host, String.format(Locale.US, "%02d", rankNo), 12, Ui.SUB, false);
            no.setMinWidth(host.dp(32));
            row.addView(no);
        }
        TextView nm = Ui.tv(host, e.name, 14, blank ? Ui.SUB : Ui.TEXT, false);
        nm.setSingleLine(true);
        nm.setEllipsize(android.text.TextUtils.TruncateAt.END);
        nm.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(nm);
        TextView cnt = Ui.tv(host, e.count + " 笔", 11, Ui.HINT, false);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.leftMargin = host.dp(6);
        clp.rightMargin = host.dp(8);
        row.addView(cnt, clp);
        row.addView(Ui.tv(host, Ui.money(e.cents), 14, Ui.TEXT, true));
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                host.openMerchantDetailsFromStats(blank ? "" : e.name, 0);
            }
        });
        card.addView(row);
    }

    private void addEmptyBox(LinearLayout col, String text) {
        LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        Ui.pad(box, host, 0, 40, 0, 36);
        box.addView(Ui.tv(host, text, 14, Ui.SUB, false));
        col.addView(box);
    }

    private void statsTrendCard(LinearLayout col) {
        if (trend == null) trend = db.expenseTrend(from, to, statsPeriod);
        List<String> labels = trend.labels;
        List<Long> values = trend.values;
        long max = trend.max;
        if (max <= 0) {
            addEmptyBox(col, "这段时间还没有支出记录");
            return;
        }
        LinearLayout card = host.card();
        Ui.pad(card, host, 16, 14, 16, 12);
        LinearLayout titleRow = new LinearLayout(host);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleRow.addView(Ui.tv(host, "支出趋势", 15, Ui.TEXT, true));
        TextView sp = new TextView(host);
        sp.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
        titleRow.addView(sp);
        String unit = statsPeriod == 2 ? "按月" : "按日";
        titleRow.addView(Ui.tv(host, unit, 11, Ui.HINT, false));
        card.addView(titleRow);

        LinearLayout chart = new LinearLayout(host);
        chart.setOrientation(LinearLayout.HORIZONTAL);
        chart.setGravity(Gravity.BOTTOM);
        LinearLayout.LayoutParams chlp = Ui.mp(host, ViewGroup.LayoutParams.MATCH_PARENT, host.dp(164));
        chlp.topMargin = host.dp(12);
        for (int i = 0; i < values.size(); i++) {
            long v = values.get(i);
            LinearLayout column = new LinearLayout(host);
            column.setOrientation(LinearLayout.VERTICAL);
            column.setGravity(Gravity.BOTTOM);
            column.setLayoutParams(new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.MATCH_PARENT, 1f));
            FrameLayout box = new FrameLayout(host);
            box.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, host.dp(132)));
            if (v > 0) {
                View bar = new View(host);
                int h = Math.max(host.dp(2), (int) (host.dp(126) * v / max));
                bar.setBackground(Ui.round(host, Ui.BLUE, 3));
                FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, h, Gravity.BOTTOM);
                blp.leftMargin = host.dp(1);
                blp.rightMargin = host.dp(1);
                box.addView(bar, blp);
            }
            column.addView(box);
            TextView label = Ui.tv(host, labels.get(i), 9, Ui.SUB, false);
            label.setGravity(Gravity.CENTER);
            label.setSingleLine(true);
            label.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            column.addView(label);
            chart.addView(column);
        }
        card.addView(chart, chlp);
        col.addView(card);
    }

}
