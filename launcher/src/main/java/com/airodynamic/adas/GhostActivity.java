package com.airodynamic.adas;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;

/**
 * Ghost Race on Firefox's engine, in its OWN process (":ghost"). If the Firefox engine crashes,
 * only this window closes: the launcher keeps running and the "Select a Home app" box can't appear
 * (2026-11-11: the engine inside the launcher took the whole launcher down).
 * The window sits exactly over the launcher's Ghost Race area; the rest of the launcher stays usable.
 */
public class GhostActivity extends Activity {
    static final String X = "x", Y = "y", W = "w", H = "h", THEME = "theme";
    /** Sent by the launcher when its colour changes (theme dots or Auto Sport). */
    static final String ACTION_THEME = "com.airodynamic.adas.GHOST_THEME";
    /** NATEE Settings opened: step behind the launcher so Settings isn't covered by the map (Air 2026-11-22) */
    static final String ACTION_HIDE = "com.airodynamic.adas.GHOST_HIDE";
    private final android.content.BroadcastReceiver hideRx = new android.content.BroadcastReceiver() {
        @Override public void onReceive(android.content.Context c, Intent i) { moveTaskToBack(true); }
    };
    /** (Air 2026-12-22) a Ghost Race voice command ("action:ghost"), done on the page where it is: the window keeps its size
     *  and place (the old way, through the address, made it big) */
    static final String ACTION_VOICE = "com.airodynamic.adas.GHOST_VOICE";
    private final android.content.BroadcastReceiver voiceRx = new android.content.BroadcastReceiver() {
        @Override public void onReceive(android.content.Context c, Intent i) {
            String v = i.getStringExtra("cmd");
            if (v == null || gecko == null) return;
            int k = v.indexOf(':');
            String act = (k < 0 ? v : v.substring(0, k)).replaceAll("[^a-z_]", ""), who = (k < 0 ? "" : v.substring(k + 1)).replace("'", "").replace("\\", "");
            // the ghost's name goes in %-encoded (Thai letters, no quotes can break out)
            gecko.load(MINI_JS.substring(0, MINI_JS.length() - "void 0".length()) + ROUTE_JS + VOICE_JS
                    + "window.__nlCmd('" + act + "',decodeURIComponent('" + android.net.Uri.encode(who) + "'));void 0");
        }
    };
    private String baseUrl;
    private FrameLayout frame;
    /** Window frame in the launcher's colour: blue, red, or black for the white theme (user, 2026-11-12). */
    private void setFrame(String t) {
        int col = "red".equals(t) ? 0xFF6B1018 : "white".equals(t) ? 0xFF9AA0A8 : 0xFF1C3D78;   // dark red / black / dark blue (user, 2026-11-12)
        int ai = t == null ? -1 : t.indexOf("accent=");
        if (ai >= 0) try {   // (2026-11-29) the launcher's newer colours: the frame in a darker shade of it
            int a = (int) Long.parseLong(t.substring(ai + 7, ai + 13), 16);
            col = Color.rgb(Math.round(Color.red(a) * 0.45f), Math.round(Color.green(a) * 0.45f), Math.round(Color.blue(a) * 0.45f));
        } catch (Throwable ignored) { }
        if (frame == null) return;
        android.graphics.drawable.GradientDrawable g = Ui.round(Color.BLACK, 0, 18, this);
        g.setStroke(Ui.dp(this, 3), col);
        frame.setBackground(g);
    }
    private final android.content.BroadcastReceiver themeRx = new android.content.BroadcastReceiver() {
        @Override public void onReceive(android.content.Context c, Intent i) {
            String t = i.getStringExtra(THEME);
            if (t != null) { theme = t; setFrame(t); if (gecko != null) gecko.load(baseUrl + "#natee=" + t + (mode == 0 ? "" : "&mini=1")); }
        }
    };
    private GeckoGhost gecko;

    static final String SHARE = "share";
    private String shareHash;   // sent once with the next # change, then cleared
    static final String AREAS = "areas", ACTION_STOPPED = "com.airodynamic.adas.GHOST_STOPPED";
    /** (Air 2026-11-28) the AI chat box and the small Ghost Race window never sit on the same side: Ghost Race tells
     *  where it is (SLOT: 0 big, 1 / 2 small, -1 closed); the AI box asks it to move (MOVE) or asks where it is (ASK) */
    static final String ACTION_SLOT = "com.airodynamic.adas.GHOST_SLOT", ACTION_MOVE = "com.airodynamic.adas.GHOST_MOVE",
            ACTION_ASK = "com.airodynamic.adas.GHOST_ASK";
    private void tellSlot(int m) { try { sendBroadcast(new Intent(ACTION_SLOT).setPackage(getPackageName()).putExtra("mode", m)); } catch (Throwable ignored) { } }
    private final android.content.BroadcastReceiver slotRx = new android.content.BroadcastReceiver() {
        @Override public void onReceive(android.content.Context c, Intent i) {
            if (ACTION_MOVE.equals(i.getAction())) {
                int to = i.getIntExtra("slot", 0);
                // the big music box asks for the right place, out of its way (not remembered) (2026-12-06)
                if (i.getBooleanExtra("music", false)) { if (areas != null && areas.length >= 16 && mode != 3) { mode = 3; place(); } }
                else if (mode != 0 && (to == 1 || to == 2) && to != mode) { mode = to; place(); }
            } else tellSlot(mode);
        }
    };
    /**
     * @param areas screen boxes {x, y, w, h} x3: big (windows 1+2), window 1, window 2. Ghost Race runs in its own
     *              task, so going Home or opening another app never ends it: it keeps recording (user, 2026-11-13).
     */
    static void open(Activity from, int[] areas, String theme) { open(from, areas, theme, null); }
    /** @param share "&share_text=…" for Ghost Race's destination search (a place shared to NATEE), or null */
    static void open(Activity from, int[] areas, String theme, String share) {
        Intent i = new Intent(from, GhostActivity.class).putExtra(AREAS, areas).putExtra(THEME, theme).putExtra(SHARE, share)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        from.startActivity(i);
        from.overridePendingTransition(0, 0);
    }

    // 0 = big (windows 1+2, all of Ghost Race), 1 = small in window 1, 2 = small in window 2 (map only)
    private int mode;
    private int[] areas;
    private String theme = "blue";
    private android.widget.Button bSmall, bStop, bEnlarge, bMove, bMoveR, bAgain, bMini;
    /** small places 1, 2 (and 3 = over the trip window) in screen order left → right (2026-12-06) */
    private int[] smallOrder() {
        int n = areas != null && areas.length >= 16 ? 3 : 2;
        Integer[] o = new Integer[n]; for (int k = 0; k < n; k++) o[k] = k + 1;
        java.util.Arrays.sort(o, (a, b) -> Integer.compare(areas[a * 4], areas[b * 4]));
        int[] r = new int[n]; for (int k = 0; k < n; k++) r[k] = o[k]; return r;
    }
    private int smallIdx() { int[] o = smallOrder(); for (int k = 0; k < o.length; k++) if (o[k] == mode) return k; return 0; }
    private void step(int d) {
        int[] o = smallOrder(); int k = Math.max(0, Math.min(o.length - 1, smallIdx() + d));
        mode = o[k]; saveSlot(); place();
    }
    private void saveSlot() { if (mode >= 1) getSharedPreferences("ghost_win", MODE_PRIVATE).edit().putInt("slot", mode).apply(); }
    /** the last small place used (remembered, 2026-12-06) */
    private int lastSlot() {
        int s = getSharedPreferences("ghost_win", MODE_PRIVATE).getInt("slot", 1);
        return s == 3 && (areas == null || areas.length < 16) ? 2 : (s < 1 || s > 3 ? 1 : s);
    }
    // (Air 2026-12-09) small window: the ● REC sign is gone; ● REC and ▶ Play buttons sit either side of Ghost Race's
    // ◎ / navigation pair at the bottom. Tap = Ghost Race's own start / pause / resume, hold = its own hold-to-stop.
    private android.widget.Button bRec, bPlay;
    /**
     * Put into Ghost Race's page (its source isn't here, so the launcher adds this from outside, 2026-12-09):
     * the ETA card on the top left in the small window (out from under ▁), __nlBtn('rec'|'play'|'pause'|'stop') to press its
     * own buttons, and "natee://btn?k=..&p=.." whenever their state changes (read from the icons the
     * buttons show: ‖ = running, ▷ = paused). Safe to send again: it only sets itself up once per page load.
     */
    private static final String MINI_JS = "javascript:(function(){var d=document;"
            + "if(!d.getElementById('nl-mini')){var s=d.createElement('style');s.id='nl-mini';"
            + "s.textContent='html[data-natee-mini] .map-area__eta{left:8px!important;right:auto!important;margin-left:0!important;"
            + "margin-right:0!important;max-width:calc(100vw - 130px)!important;justify-content:flex-start!important}"
            // (Air 2026-12-16) Ghost Race's own messages ("I agree, start driving") opened behind the small map, so Rec. and
            // Run seemed to do nothing: in front of it, between the top and bottom buttons
            + "html[data-natee-mini] .sheet-overlay{z-index:9600!important;box-sizing:border-box!important;padding:50px 4px 62px!important;justify-content:center!important}"
            + "html[data-natee-mini] .sheet-overlay .sheet{width:auto!important;max-width:none!important;height:auto!important;max-height:calc(100vh - 112px)!important;border-radius:14px!important;padding:8px 12px!important;gap:6px!important}"
            + "html[data-natee-mini] .sheet-overlay .sheet__body{overflow-y:auto!important;gap:4px!important}"
            + "html[data-natee-mini] .sheet-overlay .sheet__header{padding:0!important;margin:0 0 4px!important}"
            + "html[data-natee-mini] .sheet-overlay .sheet-empty{margin:0!important;padding:3px 0!important;font-size:13px!important}"
            + "html[data-natee-mini] .sheet-overlay .sheet-action--primary{position:sticky;bottom:0;z-index:2}"
            + "html[data-natee-mini] .drive-terms{margin:4px 0!important}"
            + "';"
            + "(d.head||d.documentElement).appendChild(s);}"
            // (Air 2026-12-13: fine with only the traffic ghost, slow with own ghosts) no endless blinking / pulsing
            + "if(!d.getElementById('nl-calm')){var c=d.createElement('style');c.id='nl-calm';"
            + "c.textContent='.map-marker-glow,.speed-graph__head-glow,.maplibregl-user-location-dot:before{animation:none!important}"
            + ".car-exhaust__puff{animation:none!important;opacity:0!important}';"
            + "(d.head||d.documentElement).appendChild(c);}"
            // each ghost racing you while you drive ticks every 0.1 s and redraws the whole map screen each time: 0.5 s
            // instead (it uses the real clock, so position and gaps stay right). Only that timer (its code is the only
            // one with the word ghostLivePosition): Ghost run replays stay smooth (Air 2026-12-14: replay ghosts jumped)
            + "if(!window.__nlSlowGhost){window.__nlSlowGhost=1;var si=window.setInterval;"
            + "window.setInterval=function(f,ms){var a=[].slice.call(arguments);"
            + "if(ms===100&&typeof f==='function'&&String(f).indexOf('ghostLivePosition')>=0)a[1]=500;return si.apply(window,a);};}"
            + "if(window.__nlBtn)return;"
            // (Air 2026-12-16: pause / stop did nothing) three things can run in Ghost Race: Rec. (r), the purple Run (u: a
            // drive without recording) and Ghost run (g). Run was unknown here, so it looked as if nothing ran. Sent: what runs
            // (k), 1 running / 2 paused (p), its time in seconds (t) and the colours of its own buttons (cr, cu, cg).
            + "function pr(w){var p=d.querySelector('.control-bar__pair--'+w);return p?p.querySelectorAll('button'):[];}"
            + "function ic(b){var q=b&&b.querySelector('path');return q&&(q.getAttribute('d')||'').indexOf('M9 6v12')===0?1:2;}"
            + "function cu(){var a=pr('drive'),l=pr('lap'),g=pr('ghost');if(a.length>1&&!a[1].disabled)"
            + "return a[0].querySelector('.control-button__rec-duration')?{k:'r',p:ic(a[0]),m:a[0],s:a[1]}:{k:'u',p:ic(l[1]),m:l[1],s:a[1]};"
            + "if(g.length>1&&!g[1].disabled)return {k:'g',p:ic(g[0]),m:g[0],s:g[1]};return {k:'n',p:0};}"
            + "window.__nlBtn=function(a){var c=cu(),b=a==='rec'?pr('drive')[0]:a==='play'?pr('lap')[1]:c.m;"
            + "if(a!=='stop'){if((a==='pause')===(c.k!=='n')&&b&&!b.disabled)b.click();setTimeout(rp,200);return;}"
            + "var t=c.s;if(!t)return;var o={bubbles:true,cancelable:true,pointerId:7,isPrimary:true,clientX:1,clientY:1,button:0};"
            + "t.dispatchEvent(new PointerEvent('pointerdown',o));setTimeout(function(){t.dispatchEvent(new PointerEvent('pointerup',o));rp();},1200);};"
            + "function sd(m){var f=d.createElement('iframe');f.style.display='none';f.src='natee://'+m;d.body.appendChild(f);setTimeout(function(){f.remove();},2000);}"
            + "function rgb(t){var m=/rgba?\\(([^)]+)\\)/.exec(t||'');return m?m[1].split(/[ ,\\/]+/).map(Number):null;}"
            + "function hx(c,u){var a=c.length>3?c[3]:1;return [0,1,2].map(function(i){return ('0'+Math.round(c[i]*a+u[i]*(1-a)).toString(16)).slice(-2);}).join('');}"
            + "function co(b){if(!b)return '-';var y=getComputedStyle(b),u=rgb(getComputedStyle(d.body).backgroundColor)||[7,18,38];if(u[3]===0)u=[7,18,38];"
            + "var c=rgb(y.backgroundImage)||rgb(y.backgroundColor)||u;return hx(c,u)+'.'+hx(rgb(y.color)||[255,255,255],u);}"
            + "function rs(){var e=d.querySelector('.control-button__rec-duration');var t=e?e.textContent.trim():'';"
            + "return /^[0-9]+(:[0-9]+)+$/.test(t)?t.split(':').reduce(function(a,x){return a*60+(+x);},0):0;}"
            + "var last='',ks='n',gs=0,gl=Date.now(),sn=0;"
            + "function rp(){var c=cu(),now=Date.now();if(c.k!==ks){gs=0;ks=c.k;}else if(c.p===1)gs+=now-gl;gl=now;"
            + "var g=pr('ghost');var m='btn?k='+c.k+'&p='+c.p+'&cr='+co(pr('drive')[0])+'&cu='+co(pr('lap')[1])+'&cg='+(g.length?co(g[0]):'-');"
            + "if(m!==last||(c.p===1&&now-sn>30000)){last=m;sn=now;sd(m+'&t='+(c.k==='r'?rs():Math.round(gs/1000)));}}"
            + "setInterval(rp,1000);"
            // (2026-12-10) Ghost Race log: frames drawn per second and frames slower than 0.2 s, every 30 s
            + "var fr=0,sl=0,lt=0,t0=Date.now();function tk(t){fr++;if(lt&&t-lt>200)sl++;lt=t;requestAnimationFrame(tk);}"
            + "requestAnimationFrame(tk);setInterval(function(){var dt=Math.max(1,(Date.now()-t0)/1000);t0=Date.now();"
            + "sd('perf?f='+(fr/dt).toFixed(1)+'&s='+sl+'&h='+(d.hidden?1:0));fr=0;sl=0;lt=0;},30000);"
            + "})();void 0";
    /** (Air 2026-12-22) voice: window.__nlCmd(action, ghost) does it on the page. rec / play / pause / stop press Ghost
     *  Race's own buttons (__nlBtn); compare / close_ghost / show_graph / close_graph / reposition use the small hook in
     *  Ghost Race v75 (window.__nlVoice); whole_route / follow press the ◎ button that ROUTE_JS made "whole route".
     *  A ghost is named by its colour (purple, cyan, orange, pink, white = traffic) or its number (1 = the first ghost). */
    private static final String VOICE_JS = "if(!window.__nlCmd){window.__nlCmd=function(a,c){var V=window.__nlVoice,d=document;"
            + "function pick(c){var g=V?V.ghosts():[];c=(c||'').toLowerCase();"
            + "var w=/purple|violet|lilac|\u0e21\u0e48\u0e27\u0e07/.test(c)?'b79cf7':/cyan|blue|teal|\u0e1f\u0e49\u0e32|\u0e19\u0e49\u0e33\u0e40\u0e07\u0e34\u0e19/.test(c)?'06b6d4'"
            + ":/orange|yellow|amber|gold|\u0e2a\u0e49\u0e21|\u0e40\u0e2b\u0e25\u0e37\u0e2d\u0e07/.test(c)?'f59e0b':/pink|red|magenta|rose|\u0e0a\u0e21\u0e1e\u0e39|\u0e41\u0e14\u0e07/.test(c)?'ec4899'"
            + ":/white|traffic|\u0e02\u0e32\u0e27|\u0e08\u0e23\u0e32\u0e08\u0e23/.test(c)?'ffffff':null;"
            + "for(var i=0;w&&i<g.length;i++)if((g[i].color||'').replace('#','').toLowerCase()===w)return g[i];"
            + "var n=/([1-9])/.exec(c);return n&&g[+n[1]-1]?g[+n[1]-1]:null;}"
            + "if(a==='rec'||a==='play'||a==='pause'||a==='stop'){if(window.__nlBtn)window.__nlBtn(a);return;}"
            + "if(!V&&a!=='whole_route'&&a!=='follow')return;"
            + "if(a==='compare'){var g=pick(c);if(g)V.compare(g.key);return;}"
            + "if(a==='close_ghost'){var h=pick(c);if(h&&h.id)V.remove(h.id);return;}"
            + "if(a==='show_graph'||a==='close_graph'){V.graph(a==='show_graph');return;}"
            + "if(a==='reposition'){V.repos();return;}"
            + "if(a==='whole_route'||a==='follow'){var on=d.documentElement.hasAttribute('data-nl-ov'),b=d.querySelector('.map-area__recenter');"
            + "if(b&&(a==='whole_route')!==on)b.click();}};}";
    /** a moment after the # change, so this never cuts that change short */
    /** (Air 2026-12-15) the small window also shows Ghost Race's own first two cards (Time gap, Distance diff) over the map,
     *  bottom left and right above the buttons: the same cards, so a tap switches them as in the big window. G = a card. */
    private static final String CARDS_JS = "if(!document.getElementById('nl-cards')){var kc=document.createElement('style');kc.id='nl-cards';kc.textContent='"
            + "G{position:fixed!important;z-index:9001!important;bottom:70px!important;width:130px!important;max-width:36vw!important;height:56px!important;min-height:0!important;box-sizing:border-box!important;"
            + "margin:0!important;padding:5px 8px!important;display:flex!important;flex-direction:column!important;justify-content:space-between!important;background:var(--bg-card)!important;border-radius:12px!important;overflow:hidden!important}"
            + "G:nth-child(1){left:8px!important;right:auto!important}"
            + "G:nth-child(2){right:8px!important;left:auto!important}"
            + "G .data-card__label{font-size:12px!important;line-height:1.2!important}"
            + "G .data-card__value{font-size:18px!important;font-weight:700!important;line-height:1.15!important}"
            + "G .data-card__switch{top:auto!important;bottom:7px!important;right:7px!important;font-size:10px!important;padding:0!important;border:0!important;background:none!important;letter-spacing:-0.3px}"
            + "'.replace(/G(?=[ {.:])/g,'html[data-natee-mini] .app-shell .data-grid>.data-card:nth-child(-n+2)');(document.head||document.documentElement).appendChild(kc);}";
    /** (Air 2026-12-15: the buttons on the left are too small) Ghost Race's left bar: 86 wide instead of 50, and the buttons
     *  share its whole height (about 40 high, 55 while recording, instead of 24-32). Aa / 3D / tilt / smoothness sit two in
     *  a row to make that room. G stands for the bar. */
    private static final String SIDE_JS = "if(!document.getElementById('nl-side')){var sc=document.createElement('style');sc.id='nl-side';sc.textContent='"
            + "G{width:86px!important;display:grid!important;grid-template-columns:1fr 1fr;grid-template-rows:auto;grid-auto-rows:minmax(27px,62px);align-content:start;gap:5px!important;overflow-y:auto!important;scrollbar-width:none}"
            + "G .top-bar,G .top-bar__icons,G .view-tabs{display:contents!important}"
            + "G .competitor-card,G .icon-button,G .view-tabs__tab{grid-column:span 2}"
            + "G .icon-button,G .view-tabs__tab,G .view-tabs .view-tabs__settings{height:auto!important;min-height:0!important;padding:0 2px!important;font-size:22px!important;display:flex!important;align-items:center;justify-content:center;border-radius:10px!important}"
            + "G .top-bar__icons .top-bar__settings{display:none!important}"
            + "G .icon-button svg{width:22px;height:22px}"
            + "G .view-tabs .view-tabs__tab{font-size:15px!important}"
            + "G .view-tabs .view-tabs__settings~.view-tabs__settings{grid-column:span 1;font-size:15px!important}"
            + "G .competitor-card{flex-direction:row!important;flex-wrap:wrap!important;gap:5px!important}"
            + "G .competitor-card__main{padding:5px 6px!important}"
            + "G .competitor-card__title{font-size:14px!important}"
            + "G .competitor-card__subtitle{font-size:12px!important}"
            + "G .competitor-card__extra-badge{flex:1 1 0!important;text-align:center;font-size:15px!important;padding:5px 0!important}"
            + "G .competitor-card__clear{flex:1 1 0!important;width:auto!important;height:32px!important;font-size:17px!important}"
            + "'.replace(/G(?=[ {])/g,'html[data-natee] .app-shell--landscape .landscape-group--top');(document.head||document.documentElement).appendChild(sc);}";
    /** (Air 2026-12-15) Ghost Race's ◎ button (top right, under day / night) is now "whole route": tap = the whole route,
     *  flat and north-up, and Ghost Race's automatic camera is held (the map can still be moved by hand); tap again, or
     *  the navigation button = back to following the car. With a destination: that route and the car; else the chosen
     *  ghosts' trips; else this drive. A longer new route is fitted again. No route at all: ◎ works as before. */
    private static final String ROUTE_JS = "if(!window.__nlOv){window.__nlOv=1;(function(){"
            + "var d=document,H=d.documentElement,on=null,fit=null;"
            + "var s=d.createElement('style');s.textContent='.map-area__recenter{font-size:0!important}.map-area__recenter::before{content:\"\";display:block;"
            + "flex:none;margin:auto;width:22px;height:22px;background:currentColor;mask:url(\"data:image/svg+xml;"
            + "utf8,<svg xmlns=\\'http://www.w3.org/2000/svg\\' viewBox=\\'0 0 24 24\\' fill=\\'none\\' stroke=\\'black\\' stroke-width=\\'2.2\\' stroke-linecap=\\'round\\' "
            + "stroke-linejoin=\\'round\\'><path d=\\'M3 8V3h5M16 3h5v5M21 16v5h-5M8 21H3v-5M7 16l4-5 3 3 3-6\\'/></svg>\") center/contain no-repeat}html[data-nl-ov] "
            + ".map-area__recenter{background:rgb(59,130,246)!important;color:white!important}';"
            + "(d.head||H).appendChild(s);"
            + "function pts(m,id){var r=[];try{var q=m.getSource(id),g=q&&q.serialize().data;if(g&&g.geojson)g=g.geojson;(function w(c){if(!c)return;"
            + "if(typeof c[0]==='number')r.push(c);else c.forEach(w);})(g&&(g.geometry?g.geometry.coordinates:null));}catch(e){}return r;}"
            + "function box(m){var p=pts(m,'traffic-ghost-route-casing'),t=pts(m,'live-trail');"
            + "if(p.length<2)['ghost-route','extra-ghost-route-0','extra-ghost-route-1','extra-ghost-route-2'].forEach(function(i){p=p.concat(pts(m,i));});"
            + "if(p.length<2)p=t;else if(t.length)p=p.concat([t[t.length-1]]);"
            + "if(p.length<2)return null;var b=[180,90,-180,-90];p.forEach(function(c){b[0]=Math.min(b[0],c[0]);b[1]=Math.min(b[1],c[1]);b[2]=Math.max(b[2],c[0]);"
            + "b[3]=Math.max(b[3],c[1]);});return b;}"
            + "var P=Object.getPrototypeOf,N=['jumpTo','easeTo','flyTo','fitBounds','setZoom','setPadding'];"
            + "function go(m,b){var z=P(m),c=m.getContainer(),w=c.clientWidth,h=c.clientHeight;fit=b;"
            + "z.setPadding.call(m,{top:0,bottom:0,left:0,right:0});"
            + "var k=z.cameraForBounds.call(m,[[b[0],b[1]],[b[2],b[3]]],{bearing:0,maxZoom:16,padding:{top:Math.min(100,h*0.22),bottom:Math.min(50,h*0.12),left:Math."
            + "min(130,w*0.16),right:Math.min(80,w*0.12)}});"
            + "if(k)z.jumpTo.call(m,{center:k.center,zoom:k.zoom,bearing:0,pitch:0});}"
            + "function free(m){N.forEach(function(n){delete m[n];});}"
            + "function start(){var m=window.__grMap,b=m&&box(m);if(!b)return false;on=m;N.forEach(function(n){m[n]=function(){return m;};});"
            + "H.setAttribute('data-nl-ov','1');go(m,b);return true;}"
            + "function stop(){if(on)free(on);on=null;fit=null;H.removeAttribute('data-nl-ov');}"
            + "d.addEventListener('click',function(e){if(!e.target.closest)return;var b=e.target.closest('.map-area__recenter');"
            + "if(!b){if(on&&e.target.closest('.map-area__nav-toggle'))stop();return;}"
            + "if(on){stop();return;}"
            + "if(start()){e.stopImmediatePropagation();e.preventDefault();}},true);"
            + "setInterval(function(){if(!on)return;var m=window.__grMap;if(m!==on){free(on);on=null;if(!m||!start())stop();return;}"
            + "var b=box(m),f=fit;if(b&&(b[0]<f[0]-0.002||b[1]<f[1]-0.002||b[2]>f[2]+0.002||b[3]>f[3]+0.002))go(m,b);},3000);"
            + "window.addEventListener('resize',function(){setTimeout(function(){if(on&&fit)go(on,fit);},600);});"
            + "})();}";
    /** (Air 2026-12-15: at 85 % all buttons and text were too small) Settings → Launcher, set on Ghost Race's map only:
     *  - map resolution 85 / 75 %: the map picture is drawn with fewer pixels and stretched; buttons, text and cards keep
     *    their normal size. (Before, the whole page was scaled, and the map even got more pixels to draw.)
     *  - navigation tilt 30°: the map can't tilt past 30°; the navigation camera measures the real map for its zoom.
     *  Checked every 3 s, so a map that Ghost Race makes again gets them too. */
    private int mapPct = 100;
    private boolean tilt30;
    private String mapJs() {
        if (mapPct == 100 && !tilt30) return "";
        return "if(!window.__nlMap){window.__nlMap=1;var mf=function(){var m=window.__grMap;if(!m)return;try{"
                + (mapPct == 100 ? "" : "if(m.getPixelRatio()!==" + (mapPct / 100f) + ")m.setPixelRatio(" + (mapPct / 100f) + ");")
                + (tilt30 ? "if(m.getMaxPitch()!==30)m.setMaxPitch(30);" : "")
                + "}catch(e){}};mf();setInterval(mf,3000);}";
    }
    private void injectMini() {
        if (frame != null) frame.postDelayed(() -> {
            if (gecko == null) return;
            // one javascript: load (two in a row could cut each other short): MINI_JS ends with "void 0"
            gecko.load(MINI_JS.substring(0, MINI_JS.length() - "void 0".length()) + mapJs() + ROUTE_JS + SIDE_JS + CARDS_JS + "void 0");
        }, 700);
    }
    /** press one of Ghost Race's own buttons: rec, play, pause (whatever runs), stop. The script goes along each time, so
     *  a page that loaded again by itself can't leave our buttons dead (it only sets itself up once). */
    private void pressPage(String act) {
        if (gecko != null) gecko.load(MINI_JS.substring(0, MINI_JS.length() - "void 0".length()) + "window.__nlBtn&&window.__nlBtn('" + act + "');void 0");
    }
    // (Air 2026-12-15) the running time in the small window: seconds at runAt, counted on here
    private int runSec;
    private long runAt;
    private String clock() {
        long t = runSec + (running == 1 ? (android.os.SystemClock.elapsedRealtime() - runAt) / 1000 : 0);
        return t < 3600 ? String.format(java.util.Locale.US, "%02d:%02d", t / 60, t % 60)
                : String.format(java.util.Locale.US, "%d:%02d:%02d", t / 3600, t / 60 % 60, t % 60);
    }
    private final Runnable recPlayTick = new Runnable() { @Override public void run() {
        frame.removeCallbacks(this);
        drawRecPlay();
        if (shownNow && mode != 0 && running == 1) frame.postDelayed(this, 1000);
    } };
    /** what runs in Ghost Race: r = recording, u = the purple Run, g = Ghost run, n = nothing; 1 = running, 2 = paused */
    private String what = "n";
    private int running = 0;
    /** Ghost Race's own button colours (background, text), as the page has them now */
    private int[] cRec = {0xFF4DA3FF, 0xFF04101F}, cRun = {0xFF7C3AED, 0xFFFFFFFF}, cGhost = {0xFF2D2936, 0xFFF09595};
    private static int[] colours(String s, int[] old) {
        try { return new int[]{0xFF000000 | Integer.parseInt(s.substring(0, 6), 16), 0xFF000000 | Integer.parseInt(s.substring(7, 13), 16)}; }
        catch (Exception e) { return old; }
    }
    /** A small-window button drawn like Ghost Race's own: the same line icons, red dot and colours, with the time under it. */
    private static final class Face extends android.graphics.drawable.Drawable {
        static final int REC = 0, PLAY = 1, PAUSE = 2, STOP = 3;
        private final android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final float dp;
        private int icon, bg, fg;
        private boolean dot, down;
        private String time;
        Face(float dp) { this.dp = dp; }
        void set(int icon, boolean dot, String time, int[] c) {
            this.icon = icon; this.dot = dot; this.time = time; bg = c[0]; fg = c[1];
            invalidateSelf();
        }
        @Override public boolean isStateful() { return true; }
        @Override protected boolean onStateChange(int[] st) {   // darker while the finger is on it
            boolean d = false; for (int x : st) if (x == android.R.attr.state_pressed) d = true;
            if (d == down) return false;
            down = d; invalidateSelf(); return true;
        }
        @Override public void draw(android.graphics.Canvas c) {
            android.graphics.RectF b = new android.graphics.RectF(getBounds());
            p.setStyle(android.graphics.Paint.Style.FILL); p.setColor(bg);
            c.drawRoundRect(b, 10 * dp, 10 * dp, p);
            float cy = b.centerY() - (time != null ? 8 * dp : 0), k = (time != null ? 20 : 24) * dp / 24f;   // icons are on a 24 x 24 grid
            boolean two = dot && icon != REC;
            if (dot) { p.setColor(0xFFEF4444); c.drawCircle(b.centerX() - (two ? 10 * dp : 0), cy, 7 * k * (two ? 0.8f : 1f), p); }
            if (icon != REC) {
                c.save();
                c.translate(b.centerX() + (two ? 9 * dp : 0) - 12 * k, cy - 12 * k); c.scale(k, k);
                p.setColor(fg); p.setStyle(android.graphics.Paint.Style.STROKE); p.setStrokeWidth(2f);
                p.setStrokeCap(android.graphics.Paint.Cap.ROUND); p.setStrokeJoin(android.graphics.Paint.Join.ROUND);
                if (icon == PAUSE) { c.drawLine(9, 6, 9, 18, p); c.drawLine(15, 6, 15, 18, p); }
                else if (icon == STOP) c.drawRoundRect(new android.graphics.RectF(6, 6, 18, 18), 2, 2, p);
                else {
                    android.graphics.Path t = new android.graphics.Path();
                    t.moveTo(7, 5.5f); t.lineTo(7, 18.5f); t.lineTo(18, 12); t.close();
                    c.drawPath(t, p);
                }
                c.restore();
            }
            if (time != null) {
                p.setStyle(android.graphics.Paint.Style.FILL); p.setColor(fg);
                p.setTypeface(android.graphics.Typeface.DEFAULT_BOLD); p.setTextAlign(android.graphics.Paint.Align.CENTER);
                p.setTextSize((time.length() > 5 ? 11 : 13.5f) * dp);
                c.drawText(time, b.centerX(), b.bottom - 8 * dp, p);
            }
            if (down) { p.setStyle(android.graphics.Paint.Style.FILL); p.setColor(0x55000000); c.drawRoundRect(b, 10 * dp, 10 * dp, p); }
        }
        @Override public void setAlpha(int a) { }
        @Override public void setColorFilter(android.graphics.ColorFilter f) { }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }
    private Face fRec, fPlay;
    /** Nothing runs: ● Rec. and the purple ▷. Something runs: one is its pause / resume with the time, the other ■ stop. */
    private void drawRecPlay() {
        if (fRec == null || fPlay == null) return;
        int main = running == 1 ? Face.PAUSE : Face.PLAY;
        if ("r".equals(what)) { fRec.set(main, true, clock(), cRec); fPlay.set(Face.STOP, false, null, cRec); }
        else if ("u".equals(what)) { fRec.set(Face.STOP, false, null, cRec); fPlay.set(main, false, clock(), cRun); }
        else if ("g".equals(what)) { fRec.set(Face.STOP, false, null, cGhost); fPlay.set(main, false, clock(), cGhost); }
        else { fRec.set(Face.REC, true, null, cRec); fPlay.set(Face.PLAY, false, null, cRun); }
    }
    /** @param left the left button (● Rec., or ■ while Run / Ghost run goes on) */
    private void smallTap(boolean left) {
        if ("n".equals(what)) pressPage(left ? "rec" : "play");
        else if (left == "r".equals(what)) pressPage("pause");
        else android.widget.Toast.makeText(this, "Hold ■ to stop", android.widget.Toast.LENGTH_SHORT).show();
    }
    private boolean smallHold(boolean left) {
        if ("n".equals(what)) return false;
        android.widget.Toast.makeText(this, "Stopping…", android.widget.Toast.LENGTH_SHORT).show();
        pressPage("stop");
        return true;
    }

    private boolean pageButtons;

    private void confirmStop() {
        new android.app.AlertDialog.Builder(this)
                .setTitle("Stop Ghost Race?").setMessage("Recording stops and Ghost Race closes.")
                .setPositiveButton("Stop", (d, w) -> {
                    sendBroadcast(new Intent(ACTION_STOPPED).setPackage(getPackageName()));
                    finish();
                }).setNegativeButton("Keep running", null).show();
    }

    /** (2026-12-10) the window places, remembered: Ghost Race reopened by Android after a crash comes without them,
     *  and then opened at a wrong size (broken layout, taps not working) */
    private void saveAreas() {
        if (areas == null || areas.length < 12) return;
        StringBuilder b = new StringBuilder();
        for (int v : areas) { if (b.length() > 0) b.append(','); b.append(v); }
        getSharedPreferences("ghost_win", MODE_PRIVATE).edit().putString("areas", b.toString()).apply();
    }
    private int[] savedAreas() {
        try {
            String[] s = getSharedPreferences("ghost_win", MODE_PRIVATE).getString("areas", "").split(",");
            if (s.length < 12) return null;
            int[] a = new int[s.length];
            for (int i = 0; i < s.length; i++) a[i] = Integer.parseInt(s[i].trim());
            return a;
        } catch (Exception e) { return null; }
    }
    /** the page lays itself out again at the window's real size, now and a moment later (after a restart or coming back) */
    private void relayoutSoon() {
        if (frame == null || gecko == null) return;
        frame.postDelayed(() -> { if (gecko != null) gecko.relayout(); }, 400);
        frame.postDelayed(() -> { if (gecko != null) gecko.relayout(); }, 1500);
    }
    private String modeName() { return !shownNow ? "hidden" : mode == 0 ? "big" : "small"; }

    /** one Ghost Race log line: frames/s, slow frames, where it is, speed, ghost / recording, song video, memory */
    private void perfLog(String what) {
        final String what0 = this.what;
        try {
            android.net.Uri u = android.net.Uri.parse("x://y/" + what);
            String f = u.getQueryParameter("f"), s = u.getQueryParameter("s");
            boolean pageHidden = "1".equals(u.getQueryParameter("h"));
            android.app.ActivityManager am = (android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE);
            android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            // the Firefox engine draws the page in its own helper processes: count all of this app's processes
            // except the launcher's own (Android may hand back a figure up to a few minutes old)
            long pssMb = 0;
            try {
                java.util.List<android.app.ActivityManager.RunningAppProcessInfo> ps = am.getRunningAppProcesses();
                if (ps != null) {
                    java.util.List<Integer> pids = new java.util.ArrayList<>();
                    for (android.app.ActivityManager.RunningAppProcessInfo p : ps)
                        if (p.processName != null && !p.processName.equals(getPackageName())) pids.add(p.pid);
                    int[] pa = new int[pids.size()];
                    for (int i = 0; i < pa.length; i++) pa[i] = pids.get(i);
                    for (android.os.Debug.MemoryInfo m : am.getProcessMemoryInfo(pa)) pssMb += m.getTotalPss() / 1024;
                }
            } catch (Throwable ignored) { }
            if (pssMb == 0) pssMb = android.os.Debug.getPss() / 1024;
            float kmh = mini != null ? mini.speedKmh() : -1;
            GhostLog.add(this, f + " fps · " + s + " slow · " + modeName() + (pageHidden ? " (page hidden)" : "")
                    + (kmh >= 0 ? " · " + Math.round(kmh) + " km/h" : "")
                    + ("r".equals(what0) ? " · REC" : "u".equals(what0) ? " · run" : "g".equals(what0) ? " · ghost run" : "")
                    + (running == 2 ? " paused" : "")
                    + (VideoActivity.live > 0 ? " · song video" : "")
                    + " · free memory " + (mi.availMem / 1048576) + " MB" + (mi.lowMemory ? " LOW" : "")
                    + " · Ghost Race uses " + pssMb + " MB");
        } catch (Throwable ignored) { }
    }

    private void place() {
        if (areas == null || areas.length < 12) return;
        saveAreas();
        if (mode == 3 && areas.length < 16) mode = 2;
        int o = mode * 4;
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.x = areas[o]; lp.y = areas[o + 1]; lp.width = areas[o + 2]; lp.height = areas[o + 3];
        getWindow().setAttributes(lp);
        boolean big = mode == 0;
        // once Ghost Race shows its own ■ / ⇲ next to day/night, ours are hidden (an older Ghost Race keeps ours)
        bSmall.setVisibility(big && !pageButtons ? android.view.View.VISIBLE : android.view.View.GONE);
        bStop.setVisibility(big && !pageButtons ? android.view.View.VISIBLE : android.view.View.GONE);
        bAgain.setVisibility(android.view.View.GONE);
        bEnlarge.setVisibility(big ? android.view.View.GONE : android.view.View.VISIBLE);
        if (bMini != null) bMini.setVisibility(big ? android.view.View.GONE : android.view.View.VISIBLE);
        int si = big ? 0 : smallIdx(), sn = smallOrder().length;
        bMove.setVisibility(big || si == 0 ? android.view.View.GONE : android.view.View.VISIBLE);
        bMoveR.setVisibility(big || si >= sn - 1 ? android.view.View.GONE : android.view.View.VISIBLE);
        if (bRec != null) bRec.setVisibility(big ? android.view.View.GONE : android.view.View.VISIBLE);
        if (bPlay != null) bPlay.setVisibility(big ? android.view.View.GONE : android.view.View.VISIBLE);
        if (!big && frame != null) recPlayTick.run();   // the running times go on counting
        tellSlot(mode);
        String sh = shareHash == null ? "" : shareHash;
        shareHash = null;
        if (gecko != null) gecko.load(baseUrl + "#natee=" + theme + (big ? "" : "&mini=1") + sh);   // # change: no reload
        injectMini();
    }

    /** Hold ⟳: can this window reach the map servers? (white theme's day map failed, 2026-11-13) */
    private void netTest() { netTest(null); }
    private void netTest(final String gl) {
        android.widget.Toast.makeText(this, "Testing the map servers…", android.widget.Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            String[] urls = {"https://tiles.openfreemap.org/planet", "https://tiles.openfreemap.org/sprites/ofm_f384/ofm@2x.json",
                    "https://api.tomtom.com/", "https://ghostrace.airodynamic.workers.dev/", "https://www.google.com/generate_204"};
            StringBuilder sb = new StringBuilder();
            for (String u : urls) {
                long t0 = System.currentTimeMillis();
                String res;
                try {
                    java.net.HttpURLConnection con = (java.net.HttpURLConnection) new java.net.URL(u).openConnection();
                    con.setConnectTimeout(8000); con.setReadTimeout(8000);
                    con.setRequestProperty("User-Agent", "Mozilla/5.0 (Android 10; Mobile; rv:128.0) Gecko/128.0 Firefox/128.0 NATEELauncher/1");
                    res = "HTTP " + con.getResponseCode();
                    con.disconnect();
                } catch (Throwable e) { res = e.getClass().getSimpleName() + ": " + e.getMessage(); }
                sb.append(u.replace("https://", "")).append("\n   → ").append(res).append("  (").append(System.currentTimeMillis() - t0).append(" ms)\n");
            }
            // (Air 2026-11-29: map black / no roads) the map-data address from /planet, and one detailed map piece from it
            try {
                java.net.HttpURLConnection con = (java.net.HttpURLConnection) new java.net.URL("https://tiles.openfreemap.org/planet").openConnection();
                con.setConnectTimeout(8000); con.setReadTimeout(8000);
                java.io.InputStream in = con.getInputStream();
                java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[8192]; int n;
                while ((n = in.read(buf)) > 0 && bo.size() < 200_000) bo.write(buf, 0, n);
                in.close(); con.disconnect();
                String tpl = new org.json.JSONObject(bo.toString("UTF-8")).getJSONArray("tiles").getString(0);
                sb.append("Map data: ").append(tpl.replace("https://tiles.openfreemap.org/", "")).append('\n');
                String tile = tpl.replace("{z}", "14").replace("{x}", "12765").replace("{y}", "7560");
                long t0 = System.currentTimeMillis();
                java.net.HttpURLConnection c2 = (java.net.HttpURLConnection) new java.net.URL(tile).openConnection();
                c2.setConnectTimeout(8000); c2.setReadTimeout(8000);
                int code = c2.getResponseCode();
                int len = 0;
                try { java.io.InputStream i2 = code < 400 ? c2.getInputStream() : c2.getErrorStream(); if (i2 != null) { while ((n = i2.read(buf)) > 0) len += n; i2.close(); } } catch (Throwable ignored) { }
                c2.disconnect();
                sb.append("   Bangkok street piece → HTTP ").append(code).append(", ").append(len / 1024).append(" kB (").append(System.currentTimeMillis() - t0).append(" ms)\n");
            } catch (Throwable e) { sb.append("Map data: ").append(e.getClass().getSimpleName()).append(": ").append(e.getMessage()).append('\n'); }
            // (2026-11-19) download speed measured properly: a 1.7 MB file, waiting time (connection set-up until the
            // first data) shown apart from the real speed while the data flows. The old 116 kB test was mostly waiting.
            try {
                long t0 = System.currentTimeMillis();
                java.net.HttpURLConnection con = (java.net.HttpURLConnection) new java.net.URL("https://ghostrace.airodynamic.workers.dev/ghostrace.apk?t=" + t0).openConnection();
                con.setConnectTimeout(10000); con.setReadTimeout(20000);
                java.io.InputStream in = con.getInputStream();
                byte[] buf = new byte[32768]; int r = in.read(buf);
                long tFirst = System.currentTimeMillis();
                long n = Math.max(0, r);
                while ((r = in.read(buf)) > 0) n += r;
                in.close();
                long tEnd = System.currentTimeMillis();
                long flow = Math.max(1, tEnd - tFirst);
                sb.append("\nWaiting before data: ").append(tFirst - t0).append(" ms");
                sb.append("\nDownload: ").append(n / 1024).append(" kB in ").append(flow).append(" ms = ")
                        .append(n * 1000 / 1024 / flow).append(" kB/s (").append(String.format(java.util.Locale.US, "%.1f", n * 8.0 / 1000 / flow)).append(" Mbit/s)");
            } catch (Throwable e) { sb.append("\nDownload: ").append(e.getClass().getSimpleName()); }
            if (gl != null) sb.insert(0, "Map drawn by: " + gl + "\n\n");   // (2026-11-29) the map's own state first: the end was cut off
            runOnUiThread(() -> new android.app.AlertDialog.Builder(this).setTitle("Map server test (send a photo to Claude)")
                    .setMessage(sb.toString()).setPositiveButton("OK", null).show());
        }).start();
    }

    @Override protected void onNewIntent(Intent in) {
        super.onNewIntent(in);
        int[] a = in.getIntArrayExtra(AREAS);
        String sh = in.getStringExtra(SHARE);
        // voice (Air 2026-11-26): Ghost Race small on the left (1), small on the right over Engine Sound (2), or big (0)
        // voice: small on the left, in the centre (over Engine Sound) or on the right (over the trip window) (2026-12-06)
        if ("&ghost_cmd=left".equals(sh) || "&ghost_cmd=center".equals(sh) || "&ghost_cmd=right".equals(sh)) {
            if (a != null && a.length >= 12) areas = a;
            if (areas == null || areas.length < 12) return;
            int[] o = smallOrder();
            mode = sh.endsWith("left") ? o[0] : sh.endsWith("right") ? o[o.length - 1] : o[Math.min(1, o.length - 1)];
            saveSlot(); place(); return;
        }
        if ("&ghost_cmd=mini".equals(sh)) { moveTaskToBack(true); return; }   // "minimize Ghost Race" (2026-12-05)
        if (sh != null && !sh.isEmpty()) { shareHash = sh; mode = 0; }   // big, so the destination search can be seen
        if (a != null && a.length >= 12) areas = a;   // 16 with the right (trip) place
        if ((a != null && a.length >= 12) || shareHash != null) place();
    }

    @Override protected void onStop() {
        super.onStop();
        shownNow = false;
        if (gecko != null) gecko.keepActive();   // keep recording while hidden behind another app
        // (Air 2026-12-05) super-small: the bar over other apps, and the GPS logged meanwhile
        if (!isFinishing() && gecko != null) {
            if (mini == null) mini = new GhostMini(this);
            mini.show();
            // (Air 2026-12-08 idea) Ghost Race stays on screen in a tiny see-through window over every app: the page
            // keeps running as if shown (its own GPS, ETA, turns), so nothing has to be handed over afterwards.
            // If that can't be done, the old way: the page is set aside and the GPS is kept for it.
            boolean kept = keepOnTop(true);
            gecko.load("javascript:" + (kept ? "" : "window.__nateeHide&&window.__nateeHide(true);") + "window.__nateeMini=true;void 0");
            startFeed();
        }
    }
    private FrameLayout keepBox;
    /** move the page into a tiny window over other apps (on) or back into Ghost Race's own window (off) */
    private boolean keepOnTop(boolean on) {
        if (gecko == null) return false;
        android.view.View v = gecko.view();
        WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        try {
            if (on) {
                if (keepBox != null) return true;
                if (!AiChat.overlayAllowed(this)) return false;
                @SuppressWarnings("deprecation") int type = WindowManager.LayoutParams.TYPE_PHONE;
                WindowManager.LayoutParams lp = new WindowManager.LayoutParams(Ui.dp(this, 4), Ui.dp(this, 4), type,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                        android.graphics.PixelFormat.TRANSLUCENT);
                lp.gravity = Gravity.TOP | Gravity.START;
                lp.x = 0; lp.y = 0;
                lp.alpha = 0.02f;
                FrameLayout box = new FrameLayout(this);
                if (v.getParent() instanceof android.view.ViewGroup) ((android.view.ViewGroup) v.getParent()).removeView(v);
                box.addView(v, new FrameLayout.LayoutParams(-1, -1));
                wm.addView(box, lp);
                keepBox = box;
                gecko.keepActive();
                return true;
            } else {
                if (keepBox == null) return false;
                FrameLayout box = keepBox;
                keepBox = null;
                box.removeView(v);
                try { wm.removeView(box); } catch (Throwable ignored) { }
                if (v.getParent() == null) frame.addView(v, 0, new FrameLayout.LayoutParams(-1, -1));
                gecko.keepActive();
                return true;
            }
        } catch (Throwable e) {
            // something went wrong: make sure the page is back in Ghost Race's own window
            try {
                if (keepBox != null) { keepBox.removeView(v); wm.removeView(keepBox); }
            } catch (Throwable ignored) { }
            keepBox = null;
            try { if (v.getParent() == null) frame.addView(v, 0, new FrameLayout.LayoutParams(-1, -1)); } catch (Throwable ignored) { }
            return false;
        }
    }
    private boolean shownNow = true, nativeOn;
    /** the car's GPS to the page: every second in front, every 5 s while hidden (the page hardly runs then) */
    private void startFeed() {
        if (gecko == null) return;
        if (mini == null) mini = new GhostMini(this);
        mini.startGps();
        feed.removeCallbacksAndMessages(null);
        feed.post(feedTick);
    }

    private GhostMini mini;
    private final android.os.Handler feed = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable feedTick = new Runnable() { @Override public void run() {
        if (mini == null || gecko == null) return;
        // (2026-12-08: black map, 1 frame/s) a "javascript:" message to the page every second stopped the map's
        // downloads: nothing is sent while Ghost Race is on screen (it uses its own GPS then). Hidden, the points
        // are kept and handed over all together when it shows again (onStart).
        if (shownNow) { mini.drain(); feed.postDelayed(this, 5000); return; }   // on screen: not needed, keep the store small
        // (Air 2026-12-09: YouTube / Netflix full screen → the ETA and turn pop-ups froze and the next turn never came)
        // hidden, the page still runs (it kept sending its numbers) but its own GPS stops, so its ETA and next turn
        // froze. The car's GPS now goes to it every 2 s while hidden, so it keeps working out the real ETA and the
        // next turn, and the super-small bar shows them. No map is on screen then, so nothing is slowed down.
        java.util.List<double[]> fx = mini.drain();
        if (!fx.isEmpty()) sendFixes(fx);
        feed.postDelayed(this, 2000);
    } };
    private void sendFixes(java.util.List<double[]> fx) {
        StringBuilder b = new StringBuilder();
        int n = 0;
        for (double[] f : fx) {
            if (b.length() == 0) b.append("javascript:window.__nateeGeoBatch&&window.__nateeGeoBatch([");
            else b.append(',');
            b.append('[').append((long) f[0]).append(',').append(String.format(java.util.Locale.US, "%.6f,%.6f,%.2f,%.0f,%.0f", f[1], f[2], f[3], f[4], f[5])).append(']');
            if (++n % 300 == 0) { b.append("]);void 0"); gecko.load(b.toString()); b.setLength(0); }
        }
        if (b.length() > 0) { b.append("]);void 0"); gecko.load(b.toString()); }
    }
    @Override protected void onStart() {
        super.onStart();
        shownNow = true;
        if (gecko == null) return;
        keepOnTop(false);
        if (mini != null) {
            mini.hide();
            sendFixes(mini.drain());
            gecko.load("javascript:window.__nateeHide&&window.__nateeHide(false);window.__nateeMini=false;void 0");
        }
        startFeed();
        if (frame != null) recPlayTick.run();
        relayoutSoon();   // (2026-12-10) back from the tiny hidden window: lay the page out at the real size again
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Intent in = getIntent();
        shareHash = in.getStringExtra(SHARE);   // a place shared to NATEE (ShareActivity)
        Window win = getWindow();
        win.requestFeature(Window.FEATURE_NO_TITLE);
        win.setBackgroundDrawableResource(android.R.color.transparent);
        win.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        // screen coordinates; touches outside go to the launcher behind
        win.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
        WindowManager.LayoutParams lp = win.getAttributes();
        lp.gravity = Gravity.TOP | Gravity.START;
        areas = in.getIntArrayExtra(AREAS);
        boolean noAreas = areas == null || areas.length < 12;
        if (noAreas) areas = savedAreas();   // reopened without the window places (after a crash): the last ones used
        // (2026-12-10) "running" mark: still there at the next open = Ghost Race didn't close normally last time
        java.io.File runMark = new java.io.File(getFilesDir(), "ghost-running");
        boolean lastEndedBadly = runMark.exists();
        try { //noinspection ResultOfMethodCallIgnored
            runMark.createNewFile(); } catch (Exception ignored) { }
        if (lastEndedBadly) GhostLog.add(this, "⚠ Ghost Race didn't close normally last time (crashed or stopped by Android)");
        if (in.getStringExtra(THEME) != null) theme = in.getStringExtra(THEME);
        if (areas != null && areas.length >= 4) { lp.x = areas[0]; lp.y = areas[1]; lp.width = areas[2]; lp.height = areas[3]; }
        lp.windowAnimations = 0;
        win.setAttributes(lp);
        setFinishOnTouchOutside(false);

        Theme th = new Prefs(this).theme();
        frame = new FrameLayout(this);
        FrameLayout root = frame;
        int bw = Ui.dp(this, 3);
        setFrame(in.getStringExtra(THEME));
        root.setPadding(bw, bw, bw, bw);
        try {
            // size: Android's own scale times the Settings choice; 100 % = Android's own
            // The page itself always stays at 100 % (Air 2026-12-15); Settings → map resolution is set on the map (mapJs)
            int zoom = 100;
            mapPct = new Prefs(this).ghostScale();
            tilt30 = new Prefs(this).ghostTilt30();
            float sysDensity = getResources().getDisplayMetrics().density;
            float density = zoom == 100 ? 0 : sysDensity * zoom / 100f;
            android.util.DisplayMetrics dmx = getResources().getDisplayMetrics();
            GhostLog.add(this, "open · map resolution " + mapPct + "%" + (tilt30 ? ", tilt 30" : "") + " (screen " + dmx.widthPixels + "x" + dmx.heightPixels
                    + ", scale " + String.format(java.util.Locale.US, "%.2f", density == 0 ? sysDensity : density) + ")"
                    + (noAreas ? " · reopened without window places" + (areas == null ? ", none saved" : ", used the last ones") : "")
                    + (VideoActivity.live > 0 ? " · song video open" : ""));
            // landscape from the start, in the launcher's colour (Ghost Race reads both from the address)
            String t = in.getStringExtra(THEME);
            baseUrl = EngineHost.GHOST_URL + "?natee=1&natee-theme=" + (t == null ? "blue" : t);
            gecko = new GeckoGhost(this, baseUrl, density);
            registerReceiver(themeRx, new android.content.IntentFilter(ACTION_THEME));
            registerReceiver(hideRx, new android.content.IntentFilter(ACTION_HIDE));
            registerReceiver(voiceRx, new android.content.IntentFilter(ACTION_VOICE));
            android.content.IntentFilter sf = new android.content.IntentFilter(ACTION_MOVE);
            sf.addAction(ACTION_ASK);
            registerReceiver(slotRx, sf);
            root.addView(gecko.view(), new FrameLayout.LayoutParams(-1, -1));
        } catch (Throwable t) {
            TextView err = Ui.text(this, "Firefox engine didn't start (" + t.getClass().getSimpleName() + ")\n"
                    + "Settings → Ghost Race browser → car's built-in", 16, Color.WHITE, true);
            err.setGravity(Gravity.CENTER);
            root.addView(err, new FrameLayout.LayoutParams(-1, -1));
        }
        if (checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            android.widget.Toast.makeText(this, "Location is not allowed for NATEE yet: Ghost Race can't find GPS", android.widget.Toast.LENGTH_LONG).show();
        // big: ▭ Small, ⟳, ■ Stop  ·  small: ⤢ Enlarge, → 2 / 1 ←, ● REC (user, 2026-11-13)
        bSmall = Ui.chip(this, "▭  Small", false, th, v -> { mode = lastSlot(); place(); });
        bSmall.setAlpha(0.9f);
        FrameLayout.LayoutParams sl = new FrameLayout.LayoutParams(-2, Ui.dp(this, 40), Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        sl.topMargin = Ui.dp(this, 4);
        root.addView(bSmall, sl);
        bSmall.setOnLongClickListener(v -> { netTest(); return true; });   // hold "Small": map-server test
        bAgain = Ui.chip(this, "⟳", false, th, v -> { if (gecko != null) gecko.reload(); });
        bAgain.setAlpha(0.85f);
        bAgain.setVisibility(android.view.View.GONE);   // removed (user, 2026-11-13); reload still happens by itself
        FrameLayout.LayoutParams al = new FrameLayout.LayoutParams(Ui.dp(this, 44), Ui.dp(this, 40), Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        al.topMargin = Ui.dp(this, 4);
        al.rightMargin = Ui.dp(this, 330);
        root.addView(bAgain, al);
        bStop = Ui.chip(this, "■  Stop", false, th, v -> confirmStop());
        // the new Ghost Race has ■ and ⇲ next to its day/night button (2026-11-16): those reach us here
        // (2026-12-10) the engine's page crashed or was stopped: logged, and once it has reopened, the window places,
        // the page's layout and the REC / Play helper are all set again (it came back in a broken layout before)
        if (gecko != null) gecko.onEvent = ev -> {
            GhostLog.add(this, "⚠ page " + ev + " · " + modeName() + (VideoActivity.live > 0 ? " · song video open" : ""));
            if (ev.startsWith("reopened")) { place(); relayoutSoon(); }
        };
        if (gecko != null) gecko.onNatee = what -> {
            if ("stop".equals(what)) confirmStop();
            else if ("small".equals(what)) { mode = lastSlot(); place(); }
            else if ("hello".equals(what)) {
                pageButtons = true; place(); relayoutSoon();
                if (gecko != null) gecko.loadedOk();
                GhostLog.add(this, "page loaded · " + modeName());
            }
            else if (what.startsWith("perf?")) perfLog(what);   // (2026-12-10) every 30 s from the page
            else if (what.startsWith("btn?")) {   // (2026-12-09) Rec. / Ghost run state, for ● REC and ▶ Play
                android.net.Uri u = android.net.Uri.parse("x://y/" + what);
                String runs = u.getQueryParameter("k");
                this.what = runs == null ? "n" : runs;
                try { running = Integer.parseInt(u.getQueryParameter("p")); } catch (Exception e) { running = 0; }
                try { runSec = Integer.parseInt(u.getQueryParameter("t")); } catch (Exception e) { runSec = 0; }
                runAt = android.os.SystemClock.elapsedRealtime();
                cRec = colours(u.getQueryParameter("cr"), cRec);
                cRun = colours(u.getQueryParameter("cu"), cRun);
                cGhost = colours(u.getQueryParameter("cg"), cGhost);
                recPlayTick.run();
            }
            else if ("paste".equals(what)) {   // (2026-12-05) 📋 in Ghost Race's search: what was copied goes into the box
                String t = "";
                try {
                    android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip().getItemCount() > 0) {
                        CharSequence cs = cm.getPrimaryClip().getItemAt(0).coerceToText(this);
                        if (cs != null) t = cs.toString();
                    }
                } catch (Throwable ignored) { }
                if (t.isEmpty()) android.widget.Toast.makeText(this, "Nothing copied yet: in Google Maps tap Share → Copy", android.widget.Toast.LENGTH_LONG).show();
                else if (gecko != null) {   // as base64: a link's % and # would be changed on the way in
                    String b64 = android.util.Base64.encodeToString(t.getBytes(java.nio.charset.StandardCharsets.UTF_8), android.util.Base64.NO_WRAP);
                    gecko.load("javascript:window.__nateePaste&&window.__nateePaste(decodeURIComponent(escape(atob('" + b64 + "'))));void 0");
                }
            }
            else if (what.startsWith("mini?")) { if (mini != null) try { mini.update(java.net.URLDecoder.decode(what.substring(5), "UTF-8")); } catch (Exception ignored) { } }
            // (Air 2026-11-29) a colour tapped in Ghost Race's settings: the launcher takes it (and Ghost Race follows)
            else if (what.startsWith("theme:")) sendBroadcast(new Intent(LauncherActivity.ACTION_SET_THEME).setPackage(getPackageName()).putExtra("t", what.substring(6)));
            else if (what.startsWith("nettest")) {   // hold Ghost Race's own ⇲ (2026-11-18); ?gl= what draws the map
                String gl = null;
                int q = what.indexOf("gl=");
                if (q >= 0) try { gl = java.net.URLDecoder.decode(what.substring(q + 3), "UTF-8"); } catch (Exception ignored) { }
                netTest(gl);
            }
        };
        bStop.setAlpha(0.9f);
        FrameLayout.LayoutParams stl = new FrameLayout.LayoutParams(-2, Ui.dp(this, 40), Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        stl.topMargin = Ui.dp(this, 4);
        stl.rightMargin = Ui.dp(this, 150);   // just left of "Small" (user, 2026-11-13)
        root.addView(bStop, stl);
        bEnlarge = Ui.chip(this, "⤢", false, th, v -> { mode = 0; place(); });   // symbol only (user, 2026-11-16)
        FrameLayout.LayoutParams el = new FrameLayout.LayoutParams(Ui.dp(this, 44), Ui.dp(this, 40), Gravity.TOP | Gravity.END);
        el.topMargin = el.rightMargin = Ui.dp(this, 6);
        root.addView(bEnlarge, el);
        bMini = Ui.chip(this, "▁", false, th, v -> moveTaskToBack(true));   // (2026-12-05) super-small: the bar over other apps
        FrameLayout.LayoutParams mnl = new FrameLayout.LayoutParams(Ui.dp(this, 44), Ui.dp(this, 40), Gravity.TOP | Gravity.END);
        mnl.topMargin = Ui.dp(this, 6); mnl.rightMargin = Ui.dp(this, 56);
        root.addView(bMini, mnl);
        // ◀ ▶ move the small map one place: left · centre · right (2026-12-06)
        bMove = Ui.chip(this, "◀", true, th, v -> step(-1));
        FrameLayout.LayoutParams mvl = new FrameLayout.LayoutParams(Ui.dp(this, 52), Ui.dp(this, 40), Gravity.BOTTOM | Gravity.START);
        mvl.bottomMargin = mvl.leftMargin = Ui.dp(this, 6);
        root.addView(bMove, mvl);
        bMoveR = Ui.chip(this, "▶", true, th, v -> step(1));
        FrameLayout.LayoutParams mvr = new FrameLayout.LayoutParams(Ui.dp(this, 52), Ui.dp(this, 40), Gravity.BOTTOM | Gravity.END);
        mvr.bottomMargin = mvr.rightMargin = Ui.dp(this, 6);
        root.addView(bMoveR, mvr);
        // ● REC left of Ghost Race's ◎ / navigation pair, ▶ Play right of it (that pair is 44 px each, 12 px apart,
        // centred, 10 px from the bottom): tap = start / pause / resume, hold = stop (Air 2026-12-09)
        // (Air 2026-12-09) closer to the centre, out of the way of ◀ ▶: 40 dp each, ~10 dp from the pair
        // (photo 2026-12-09: the old margins put them right over ◀ ▶: in a FrameLayout a centred child moves by the
        // whole margin, not half)
        float d1 = Ui.dp(this, 100) / 100f;
        bRec = Ui.chip(this, "", false, th, v -> smallTap(true));
        bRec.setOnLongClickListener(v -> smallHold(true));
        bRec.setBackground(fRec = new Face(d1));
        // 48 x 50, centred on the pair beside them (a centred child moves by the full margin)
        FrameLayout.LayoutParams rcl = new FrameLayout.LayoutParams(Ui.dp(this, 48), Ui.dp(this, 50), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        rcl.bottomMargin = Ui.dp(this, 7);
        rcl.rightMargin = Ui.dp(this, 82);
        root.addView(bRec, rcl);
        bPlay = Ui.chip(this, "", false, th, v -> smallTap(false));
        bPlay.setOnLongClickListener(v -> smallHold(false));
        bPlay.setBackground(fPlay = new Face(d1));
        FrameLayout.LayoutParams pll = new FrameLayout.LayoutParams(Ui.dp(this, 48), Ui.dp(this, 50), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        pll.bottomMargin = Ui.dp(this, 7);
        pll.leftMargin = Ui.dp(this, 82);
        root.addView(bPlay, pll);
        drawRecPlay();
        setContentView(root);
        // (Air 2026-11-26: after the keyboard closed, Ghost Race stayed squeezed) the keyboard slides the window instead
        // of shrinking the page, and when the window gets its full height back the page is told to lay out again
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN);
        final int[] lastH = {0};
        root.getViewTreeObserver().addOnGlobalLayoutListener(() -> {
            int hNow = root.getHeight();
            if (lastH[0] > 0 && hNow > lastH[0] && gecko != null) root.postDelayed(() -> gecko.relayout(), 250);
            lastH[0] = hNow;
        });
        place();
        reloadWhenOnline();
    }

    /**
     * Right after the car starts, its internet isn't up yet: Ghost Race's map then fails ("NetworkError",
     * 2026-11-12). If the window opens without working internet, load the page again once it is there.
     * Only for that first load: a dropout later (a tunnel) never reloads, so a race in progress is safe.
     */
    private android.net.ConnectivityManager.NetworkCallback netCb;
    private void reloadWhenOnline() {
        try {
            final android.net.ConnectivityManager cm = (android.net.ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            android.net.Network n = cm.getActiveNetwork();
            android.net.NetworkCapabilities caps = n == null ? null : cm.getNetworkCapabilities(n);
            if (caps != null && caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)) return;
            netCb = new android.net.ConnectivityManager.NetworkCallback() {
                @Override public void onCapabilitiesChanged(android.net.Network net, android.net.NetworkCapabilities nc) {
                    if (!nc.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)) return;
                    try { cm.unregisterNetworkCallback(this); } catch (Exception ignored) { }
                    netCb = null;
                    runOnUiThread(() -> { if (gecko != null) gecko.reload(); });
                }
            };
            cm.registerDefaultNetworkCallback(netCb);
        } catch (Throwable ignored) { }
    }

    @Override protected void onDestroy() {
        feed.removeCallbacksAndMessages(null);
        keepOnTop(false);
        if (mini != null) { mini.hide(); mini.stopGps(); }
        GhostKeep.stop(this);
        tellSlot(-1);
        try { unregisterReceiver(slotRx); } catch (Exception ignored) { }
        try { unregisterReceiver(themeRx); } catch (Exception ignored) { }
        try { unregisterReceiver(hideRx); } catch (Exception ignored) { }
        try { unregisterReceiver(voiceRx); } catch (Exception ignored) { }
        if (netCb != null) try { ((android.net.ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE)).unregisterNetworkCallback(netCb); } catch (Exception ignored) { }
        if (gecko != null) gecko.close();
        if (isFinishing()) {   // a normal close: clear the "running" mark (see onCreate)
            //noinspection ResultOfMethodCallIgnored
            new java.io.File(getFilesDir(), "ghost-running").delete();
            GhostLog.add(this, "closed");
        } else GhostLog.add(this, "window ended by Android (not closed by you)");
        super.onDestroy();
        // the Firefox engine is set up once per process: end this one so a new size applies next time
        // (this process only ever holds the Ghost Race window)
        // the song video shares this process (2026-11-14): only end it when no video window is open
        if (isFinishing() && VideoActivity.live <= 0) android.os.Process.killProcess(android.os.Process.myPid());
    }

    @Override public void finish() {
        super.finish();
        overridePendingTransition(0, 0);
    }
}
