package dev.mcstatus.watchtower.core.report.crashpage;

/** The one style block of the crash page. Colours are the dashboard tokens; the charts read the same variables. */
final class CrashPageCss {

    private CrashPageCss() {}

    static final String CSS = """
            :root{--bg:#0A0A0B;--s1:#121214;--s2:#18181B;--ink:#F4EFE4;--body:#D9D3C6;--mute:#A8A297;--faint:#8C877D;--hair:rgba(244,239,228,.14);--line:rgba(244,239,228,.28);--amber:#F5A524;--needs:#F2D24B;--needs-line:rgba(242,210,75,.55);--serious:#FF7A6B;--good:#34D399;--ch-tps:#4FB286;--ch-mspt:#E0A458;--ch-players:#8C877D;
            --font-body:'Inter Variable','Inter',system-ui,-apple-system,'Segoe UI',sans-serif;--font-mono:'JetBrains Mono Variable','JetBrains Mono',ui-monospace,Consolas,monospace;--font-display:'Archivo Variable','Archivo','Inter',system-ui,sans-serif}
            *{box-sizing:border-box}html,body{margin:0}
            body{background:var(--bg);color:var(--body);font:15px/1.5 var(--font-body);-webkit-font-smoothing:antialiased}
            h1,h2,h3,p{margin:0}
            .top{display:flex;align-items:center;gap:18px;padding:12px 28px;border-bottom:1px solid var(--hair);font-size:13px;color:var(--mute)}
            .brand{font:800 14px/1 var(--font-display);letter-spacing:.04em;color:var(--ink);text-transform:uppercase}.brand .hl{color:var(--amber)}
            .top .srv{color:var(--ink);font-weight:600}.top .sp{flex:1}
            .top .src{font-family:var(--font-mono);font-size:12px}
            .wrap{max-width:1040px;margin:0 auto;padding:32px 28px 56px;display:flex;flex-direction:column;gap:22px}
            .h1{font:700 30px/1.15 var(--font-display);color:var(--ink);letter-spacing:-.01em}
            .when{font-family:var(--font-mono);font-size:13px;color:var(--mute);margin-top:6px}
            .card{background:var(--s1);border:1px solid var(--hair);border-radius:3px;padding:22px 24px}
            .meta{display:flex;flex-wrap:wrap;align-items:center;gap:8px;font-family:var(--font-mono);font-size:12px;color:var(--mute)}
            .tag{display:inline-block;font:600 12px/1 var(--font-body);padding:4px 7px;border-radius:2px;border:1px solid}
            .tag.serious{color:var(--serious);border-color:rgba(255,122,107,.55);background:rgba(255,122,107,.08)}
            .tag.needs{color:var(--needs);border-color:var(--needs-line)}
            .tag.good{color:var(--good);border-color:rgba(52,211,153,.5)}
            .tag.mute{color:var(--mute);border-color:var(--line)}
            .dot{width:8px;height:8px;border-radius:50%;background:var(--serious);display:inline-block}
            .title{font:600 24px/1.25 var(--font-body);color:var(--ink);margin:12px 0 8px}
            .plain{font-size:16px;max-width:52em}
            .cause{color:var(--mute);font-size:14px;margin-top:8px}
            .facts{display:grid;grid-template-columns:repeat(4,1fr);gap:0;border-top:1px solid var(--hair);margin-top:20px;padding-top:14px}
            .facts div{padding-right:16px}.facts dt{font-size:13px;color:var(--mute)}.facts dd{margin:2px 0 0;font:600 13px/1.4 var(--font-mono);color:var(--ink);word-break:break-all}
            .do{margin-top:20px;border:1px solid var(--needs-line);background:rgba(242,210,75,.05);border-radius:3px;padding:16px 18px}
            .do .lbl{font-size:12px;font-weight:600;color:var(--needs);margin-bottom:6px}
            .do .first{font-size:16px;color:var(--ink);font-weight:500}
            .do .then{font-size:13px;color:var(--mute);margin:12px 0 4px}
            .do ol{margin:0;padding-left:20px;color:var(--body)}.do li{margin:4px 0}
            h2{font:600 19px/1.3 var(--font-body);color:var(--ink)}
            .sec-head{display:flex;justify-content:space-between;align-items:baseline;gap:12px;margin-bottom:14px}
            .sec-hint{font-family:var(--font-mono);font-size:12px;color:var(--mute)}
            .vitals{display:grid;grid-template-columns:repeat(4,1fr);gap:12px;margin-bottom:20px}
            .vital{border:1px solid var(--hair);border-radius:3px;padding:14px 16px;background:var(--bg)}
            .vital .k{font-size:13px;color:var(--mute)}.vital .v{font:600 26px/1.2 var(--font-mono);margin:6px 0 2px}
            .vital .s{font-size:12px;color:var(--faint)}
            .v.bad{color:var(--serious)}.v.warn{color:var(--amber)}.v.ok{color:var(--ink)}
            .chart-title{display:flex;justify-content:space-between;font-size:14px;font-weight:600;color:var(--ink);margin:14px 0 6px}
            .chart-title span{font:400 12px var(--font-mono);color:var(--mute)}
            .chart{width:100%;height:auto;display:block}
            .chart .grid{stroke:var(--hair);stroke-width:1}.chart .ax{fill:var(--faint);font:11px var(--font-mono)}
            .chart .budget{stroke:var(--mute);stroke-dasharray:5 4;stroke-width:1}
            .chart .frozen{fill:rgba(255,122,107,.10)}
            .chart .crashline{stroke:var(--serious);stroke-width:1.5;stroke-dasharray:3 3}.chart .crashlbl{fill:var(--serious);font:600 11px var(--font-mono)}
            .note{font-size:14px;color:var(--body);border-left:2px solid var(--amber);padding:2px 0 2px 12px;margin-bottom:6px}
            table{width:100%;border-collapse:collapse;font-size:14px}
            th{text-align:left;font-weight:500;color:var(--mute);font-size:13px;padding:6px 10px;border-bottom:1px solid var(--hair)}
            td{padding:9px 10px;border-bottom:1px solid var(--hair);color:var(--body)}td.m{font-family:var(--font-mono);font-size:13px;color:var(--ink)}
            tr.sus td{background:rgba(255,122,107,.06)}
            .log{font:12.5px/1.65 var(--font-mono);background:var(--bg);border:1px solid var(--hair);border-radius:3px;padding:12px 14px;overflow-x:auto}
            .log div{white-space:pre}.log .lv-warn{color:var(--amber)}.log .lv-error{color:var(--serious)}.log .lv-info{color:var(--mute)}
            .frames{font:12.5px/1.7 var(--font-mono);margin:0;padding:0;list-style:none}
            .frames li{display:flex;gap:12px;padding:5px 0;border-bottom:1px solid var(--hair)}
            .frames .mod{min-width:84px;color:var(--faint)}.frames .hot .mod{color:var(--serious);font-weight:600}.frames .hot .fn{color:var(--ink)}
            .frames .rep{color:var(--amber);font-weight:600}
            .frames .src{color:var(--faint);margin-left:auto;white-space:nowrap}
            .exc{font:600 13px/1.5 var(--font-mono);color:var(--serious);margin-bottom:10px;word-break:break-word}
            details{border:1px solid var(--hair);border-radius:3px;background:var(--s1)}
            summary{cursor:pointer;padding:16px 24px;font-weight:600;color:var(--ink);list-style:none}
            summary::-webkit-details-marker{display:none}summary:before{content:"\\203A";display:inline-block;margin-right:10px;color:var(--amber);transition:transform .15s}
            details[open] summary:before{transform:rotate(90deg)}
            summary .sf{font:400 13px var(--font-mono);color:var(--mute);margin-left:8px}
            pre.txt{margin:0;padding:16px 24px 24px;font:12px/1.55 var(--font-mono);color:var(--body);white-space:pre-wrap;word-break:break-word;border-top:1px solid var(--hair)}
            .foot{font-size:13px;color:var(--mute);display:flex;flex-direction:column;gap:4px;border-top:1px solid var(--hair);padding-top:16px}
            @media (max-width:760px){.facts,.vitals{grid-template-columns:1fr 1fr}.h1{font-size:24px}.wrap{padding:20px 16px}}
            @media print{:root{--bg:#fff;--s1:#fff;--ink:#111;--body:#222;--mute:#555;--faint:#777;--hair:#ddd;--line:#bbb}.top{border-color:#ddd}details{break-inside:avoid}details:not([open]) pre.txt{display:block}details::details-content{content-visibility:visible;display:block}}
            """;
}
