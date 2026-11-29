package br.dev.rose.launcher;

import static br.dev.rose.launcher.Ui.*;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.WallpaperManager;
import android.app.role.RoleManager;
import android.content.*;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.text.*;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class HomeActivity extends Activity {
    private Ui u;
    private FrameLayout base, safe, desktop, overlay;
    private View navFill, homeChoice;
    private NowPlaying media;
    private android.appwidget.AppWidgetHost widgetHost;
    private android.appwidget.AppWidgetManager widgetManager;
    private LinearLayout sheet, rail;
    private AbsListView drawerList;
    private float gestureX,gestureY;
    private boolean drawerGesture;
    private final HashMap<String,Integer> usage=new HashMap<>();
    private boolean modern(){return prefs!=null&&prefs.getBoolean("modern_home",true);}
    private int desktopRows=1,desktopColumns=1;
    private boolean desktopReady;
    private static final int CELL_H=80,CELL_W=84;
    private AlphabetIndex alphabet;
    private static final long MOTION=90L;
    private float shadeX,shadeY;
    private boolean shadeCandidate,shadeConsumed,shadeClosing;
    private SharedPreferences prefs;
    private final Catalog catalog = new Catalog();
    private volatile IconPack iconPack=IconPack.empty();
    private final android.graphics.ColorMatrixColorFilter pinkFilter=new android.graphics.ColorMatrixColorFilter(new float[]{.155f,.520f,.053f,0,69,.133f,.447f,.046f,0,34,.136f,.455f,.046f,0,61,0,0,0,1,0});
    private final ArrayList<Catalog.Entry> apps = new ArrayList<>();
    private final ArrayList<String> pins = new ArrayList<>();
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private int revision;
    private boolean loaded;
    private String page = "home", filter = "all";
    private EditText query, input;
    private AppList adapter;
    private TextView allTab, pinTab, termOutput, termStatus;
    private ScrollView log;
    private View send, abandon;
    private String draft = "";
    private int accent, surface;
    private int taskbar;
    private boolean resumed;
    private final Runnable terminalListener = () -> { if ("term".equals(page)) updateTerminal(); };
    private final BroadcastReceiver packages = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent intent) { catalog.icons.evictAll(); loadApps(); }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        u = new Ui(this); prefs = getSharedPreferences("desktop",MODE_PRIVATE);
        widgetHost=new android.appwidget.AppWidgetHost(this,2701);
        widgetManager=android.appwidget.AppWidgetManager.getInstance(this);
        // Start the redesigned desktop with only the built-in shortcuts. Subsequent updates retain user pins.
        if(!prefs.getBoolean("desktop_grid_initialized",false))prefs.edit().putString("pins","").putBoolean("desktop_grid_initialized",true).apply();
        String saved = prefs.getString("pins","");
        for(Map.Entry<String,?> e:prefs.getAll().entrySet())if(e.getKey().startsWith("usage:")&&e.getValue() instanceof Integer)usage.put(e.getKey().substring(6),(Integer)e.getValue());
        if (!saved.isEmpty()) pins.addAll(Arrays.asList(saved.split("\n")));
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER);
        getWindow().setDecorFitsSystemWindows(false);
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarContrastEnforced(false);
        base = new FrameLayout(this);
        base.setBackgroundColor(Color.TRANSPARENT);
        safe = new FrameLayout(this);base.addView(safe);
        navFill = new View(this);base.addView(navFill,new FrameLayout.LayoutParams(-1,0,Gravity.BOTTOM));
        navFill.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        base.setOnApplyWindowInsetsListener((v, in) -> {
            Insets bounds = in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
            // Keep the camera cutout and navigation area safe, even when the status bar is hidden.
            safe.setPadding(bounds.left,bounds.top,bounds.right,bounds.bottom);
            FrameLayout.LayoutParams bar=(FrameLayout.LayoutParams)navFill.getLayoutParams();
            int bottom=in.getInsets(WindowInsets.Type.navigationBars()).bottom;
            if(bar.height!=bottom){bar.height=bottom;navFill.setLayoutParams(bar);}
            navFill.setVisibility(in.isVisible(WindowInsets.Type.ime())?View.GONE:View.VISIBLE);
            return in;
        });
        setContentView(base);
        showHome();
        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_PACKAGE_ADDED); f.addAction(Intent.ACTION_PACKAGE_REMOVED);
        f.addAction(Intent.ACTION_PACKAGE_CHANGED); f.addDataScheme("package");
        if(Build.VERSION.SDK_INT>=33)registerReceiver(packages,f,Context.RECEIVER_NOT_EXPORTED);else registerReceiver(packages,f);
        loadApps();
        if (state != null) {
            String prev = state.getString("page","home");
            draft = state.getString("draft","");
            if ("apps".equals(prev)) openApps(false);
            else if ("term".equals(prev)) openTerm();
            else if ("settings".equals(prev)) openSettings();
            else if ("quick".equals(prev)) openCenter(true);
            else if ("notices".equals(prev)) openCenter(false);
            else if ("shelf".equals(prev)) openShelf();
        }
    }
    @Override protected void onResume() { super.onResume(); resumed=true; applyStatusBar(); TerminalResult.onChange = terminalListener; terminalListener.run(); updateHomeChoice(); if(media!=null)media.start(); }
    @Override protected void onPause() { resumed=false;if(media!=null)media.stop(); if (TerminalResult.onChange == terminalListener) TerminalResult.onChange = null; super.onPause(); }
    @Override protected void onDestroy() { if(media!=null)media.stop();widgetHost.stopListening();unregisterReceiver(packages);worker.shutdownNow();main.removeCallbacksAndMessages(null);super.onDestroy(); }
    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);state.putString("page",page);
        state.putString("draft","term".equals(page) && input != null ? input.getText().toString() : draft);
    }
    @Override protected void onNewIntent(Intent intent) { super.onNewIntent(intent);setIntent(intent);closeSheet(); }
    private boolean centerPage(){return "quick".equals(page)||"notices".equals(page);}
    private void applyStatusBar(){
        if(prefs==null)return;
        WindowInsetsController controller=getWindow().getInsetsController();
        if(controller==null)return;
        boolean hide=centerPage()||("home".equals(page)&&!modern()&&prefs.getBoolean("control_center",true));
        if(modern()){
            int mask=WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS|WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            controller.setSystemBarsAppearance("home".equals(page)?0:mask,mask);
            navFill.setBackgroundColor("home".equals(page)?Color.TRANSPARENT:surface);
        }
        controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        if(hide)controller.hide(WindowInsets.Type.statusBars());
        else controller.show(WindowInsets.Type.statusBars());
    }
    @Override public void onWindowFocusChanged(boolean focused){
        super.onWindowFocusChanged(focused);
        if(focused)applyStatusBar();
    }
    @Override public boolean dispatchTouchEvent(MotionEvent event){
        int action=event.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN){
            shadeConsumed=false;shadeCandidate=false;shadeClosing=false;
            drawerGesture=false;
            if(modern()&&"home".equals(page)&&desktop!=null){
                int[] pos=new int[2];desktop.getLocationOnScreen(pos);
                gestureX=event.getRawX();gestureY=event.getRawY();
                drawerGesture=gestureY-pos[1]>=desktop.getHeight()-u.dp(100);
            }
            if("home".equals(page)&&!modern()&&desktop!=null&&prefs.getBoolean("control_center",true)){
                int[] origin=new int[2];desktop.getLocationOnScreen(origin);
                shadeX=event.getRawX()-origin[0];shadeY=event.getRawY()-origin[1];
                shadeCandidate=shadeY>=0&&shadeY<=u.dp(72)&&shadeX>=0&&shadeX<=desktop.getWidth();
            }else if(centerPage()&&sheet!=null){
                int[] origin=new int[2];desktop.getLocationOnScreen(origin);
                shadeX=event.getRawX()-origin[0];shadeY=event.getRawY()-origin[1];
                shadeClosing=shadeY>=0&&shadeY<=u.dp(56);
                shadeCandidate=shadeClosing;
            }
        }else if(action==MotionEvent.ACTION_MOVE&&drawerGesture&&!shadeConsumed){
            float dx=event.getRawX()-gestureX,dy=event.getRawY()-gestureY;
            if(Math.abs(dx)>u.dp(30)&&Math.abs(dx)>Math.abs(dy))drawerGesture=false;
            else if(-dy>u.dp(36)&&-dy>Math.abs(dx)*1.4f){
                MotionEvent cancel=MotionEvent.obtain(event);cancel.setAction(MotionEvent.ACTION_CANCEL);
                super.dispatchTouchEvent(cancel);cancel.recycle();
                drawerGesture=false;shadeConsumed=true;openApps(false);return true;
            }
        }else if(action==MotionEvent.ACTION_MOVE&&shadeCandidate&&!shadeConsumed){
            int[] origin=new int[2];desktop.getLocationOnScreen(origin);
            float dx=event.getRawX()-origin[0]-shadeX,dy=event.getRawY()-origin[1]-shadeY;
            float vertical=shadeClosing?-dy:dy;
            if(Math.abs(dx)>u.dp(32)&&Math.abs(dx)>Math.abs(dy))shadeCandidate=false;
            else if(vertical>u.dp(30)&&vertical>Math.abs(dx)*1.4f){
                MotionEvent cancel=MotionEvent.obtain(event);cancel.setAction(MotionEvent.ACTION_CANCEL);
                super.dispatchTouchEvent(cancel);cancel.recycle();
                shadeCandidate=false;shadeConsumed=true;
                if(shadeClosing)closeSheet();else openCenter(shadeX>=desktop.getWidth()/2f);return true;
            }
        }
        if(shadeConsumed){if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL)shadeConsumed=false;return true;}
        if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL||action==MotionEvent.ACTION_POINTER_DOWN){shadeCandidate=false;drawerGesture=false;}
        return super.dispatchTouchEvent(event);
    }
    @Override public void onBackPressed() {
        if (!page.equals("home")) closeSheet();
        else if (!getSystemService(RoleManager.class).isRoleHeld(RoleManager.ROLE_HOME)) super.onBackPressed();
    }
    private void loadApps() {
        int sequence=++revision;
        worker.execute(() -> {
            IconPack pack=IconPack.load(this,prefs.getString("icon_pack","auto"));
            ArrayList<Catalog.Entry> list=catalog.load(this);
            for(Catalog.Entry e:list){if(Thread.currentThread().isInterrupted())return;if(pack.icon(e.key)==null)catalog.icon(this,e);}
            main.post(() -> {
                if (isDestroyed() || sequence != revision) return;
                iconPack=pack;apps.clear();apps.addAll(list);loaded=true;
                if (!prefs.contains("pins")) savePins();
                drawRail();
                if ("apps".equals(page)) refreshApps();
            });
        });
    }
    private void savePins(){prefs.edit().putString("pins",TextUtils.join("\n",pins)).apply();}
    private void colors(){
        boolean berry=prefs.getBoolean("berry",false);
        accent=berry?0xfff48ab8:ROSE; surface=berry?0xffffd9e8:0xffffe6ee;
        taskbar=berry?0xffe99abd:0xfff5a8c9;
    }
        private void showHome() {
        u.modern=modern();
        if(modern()){showModernHome();return;}
        colors();if(media!=null){media.stop();media=null;}safe.removeAllViews();page="home";overlay=null;applyStatusBar();
        navFill.setBackgroundColor(taskbar);
        if(getWindow().getInsetsController()!=null)getWindow().getInsetsController().setSystemBarsAppearance(WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
        desktop=new FrameLayout(this);safe.addView(desktop);
        boolean compact=getResources().getConfiguration().orientation==Configuration.ORIENTATION_LANDSCAPE;
        int screen=getResources().getConfiguration().screenWidthDp;
        int widgetWidth=Math.max(136,Math.min(184,screen/2-10));
        int railWidth=Math.max(84,screen-widgetWidth-24);
        desktopReady=false;
        rail=u.box(false);rail.setGravity(Gravity.TOP|Gravity.START);
        u.place(desktop,rail,railWidth,FULL,Gravity.TOP|Gravity.START,6,8,0,60);
        rail.addOnLayoutChangeListener((v,l,t,r,bottom,ol,ot,orr,ob)->{
            int rows=Math.max(1,(bottom-t)/u.dp(CELL_H)),cols=Math.max(1,(r-l)/u.dp(CELL_W));
            if(!desktopReady||rows!=desktopRows||cols!=desktopColumns){
                desktopReady=true;desktopRows=rows;desktopColumns=cols;drawRail();
            }
        });
        drawRail();
        LinearLayout info=u.box(true);info.setBackground(u.shape(surface,0,BORDER));
        LinearLayout title=u.box(false);title.setBackground(u.titleBar(accent));u.pad(title,7,0,4,0);
        ImageView titleLogo=new ImageView(this);titleLogo.setImageResource(R.drawable.rose_logo);title.addView(titleLogo,u.lp(22,22));u.gap(title,5);
        title.addView(u.text("Sakura",13,INK,"sans-serif-medium"),new LinearLayout.LayoutParams(0,WRAP,1));
        title.addView(u.iconButton(R.drawable.ic_ellipsis,"Configurações",INK,surface,14,this::openSettings),u.lp(30,30));
        info.addView(title,u.lp(FULL,32));
        LinearLayout infoBody=u.box(true);u.pad(infoBody,9,7,9,8);
        if(prefs.getBoolean("clock",true)) {
            TextClock hour=new TextClock(this);hour.setFormat24Hour("HH:mm");hour.setFormat12Hour("h:mm a");
            hour.setTypeface(Typeface.MONOSPACE);hour.setTextColor(INK);hour.setTextSize(29);hour.setIncludeFontPadding(false);
            infoBody.addView(hour);
            TextClock date=new TextClock(this);date.setFormat12Hour("EEE, dd/MM");date.setFormat24Hour("EEE, dd/MM");
            date.setTextColor(WINE);date.setTextSize(12);infoBody.addView(date);
        }
        infoBody.addView(u.text("SAKURA  /  2.0.0",11,WINE,"monospace"));
        homeChoice=u.pill("Fixar como launcher",accent,WINE,this::chooseHome);infoBody.addView(homeChoice,u.lp(FULL,32));updateHomeChoice();
        info.addView(infoBody);
        u.place(desktop,info,widgetWidth,WRAP,Gravity.TOP|Gravity.END,0,12,8,0);
        if(prefs.getBoolean("media",true)){
            int mediaWidth=Math.max(150,Math.min(218,screen-18));
            media=new NowPlaying(this,u,accent,surface,widgetHost,widgetManager,prefs);
            u.place(desktop,media.view,mediaWidth,WRAP,Gravity.TOP|Gravity.START,0,0,0,0);
            positionMedia(media.view,media.header);
            if(resumed)media.start();
        }
        LinearLayout dock=u.box(false);u.pad(dock,3,3,3,3);dock.setBackgroundColor(taskbar);
        LinearLayout menu=u.box(false);u.pad(menu,9,0,9,0);menu.setGravity(Gravity.CENTER);
        u.flatAction(menu,0x35ffffff,()->openApps(false));ImageView menuLogo=new ImageView(this);menuLogo.setImageResource(R.drawable.rose_logo);menu.addView(menuLogo,u.lp(24,24));u.gap(menu,5);
        menu.addView(u.text("Menu",14,INK,"sans-serif-medium"));dock.addView(menu,u.lp(WRAP,46));u.gap(dock,3);
        dock.addView(u.flatIcon(R.drawable.ic_search,"Buscar aplicativos",WINE,20,()->openApps(true)),u.lp(42,46));
        dock.addView(u.flatIcon(R.drawable.ic_terminal,"Terminal",WINE,20,this::openTerm),u.lp(42,46));
        dock.addView(u.flatIcon(R.drawable.ic_sliders_horizontal,"Ajustes",WINE,20,this::openSettings),u.lp(42,46));
        u.grow(dock);
        TextClock clock=new TextClock(this);clock.setFormat24Hour("HH:mm");clock.setFormat12Hour("h:mm");clock.setTextColor(INK);clock.setTextSize(13);clock.setTypeface(Typeface.MONOSPACE);clock.setGravity(Gravity.CENTER);clock.setBackgroundColor(Color.TRANSPARENT);
        dock.addView(clock,u.lp(58,46));
        u.place(desktop,dock,FULL,WRAP,Gravity.BOTTOM,0,0,0,0);
        desktop.setOnLongClickListener(v->{openSettings();return true;});
    }
    private void showModernHome(){
        colors();if(media!=null){media.stop();media=null;}
        safe.removeAllViews();page="home";overlay=null;sheet=null;desktopReady=false;
        navFill.setBackgroundColor(Color.TRANSPARENT);
        desktop=new FrameLayout(this);safe.addView(desktop);applyStatusBar();
        ScrollView scroll=new ScrollView(this);scroll.setClipToPadding(false);scroll.setVerticalScrollBarEnabled(false);
        LinearLayout content=u.box(true);u.pad(content,20,18,20,16);
        scroll.addView(content,new ScrollView.LayoutParams(FULL,WRAP));
        u.place(desktop,scroll,FULL,FULL,Gravity.TOP,0,0,0,98);
        if(prefs.getBoolean("clock",true)){
            TextClock clock=new TextClock(this);clock.setFormat24Hour("HH:mm");clock.setFormat12Hour("h:mm");
            clock.setTextSize(58);clock.setTextColor(Color.WHITE);clock.setTypeface(Typeface.create("sans-serif-light",Typeface.NORMAL));
            clock.setIncludeFontPadding(false);clock.setShadowLayer(u.dp(4),0,u.dp(1),0xb0000000);content.addView(clock);
            TextClock date=new TextClock(this);date.setFormat24Hour("EEEE, d 'de' MMMM");date.setFormat12Hour("EEEE, d 'de' MMMM");
            date.setTextSize(15);date.setTextColor(Color.WHITE);date.setShadowLayer(u.dp(3),0,u.dp(1),0xc0000000);content.addView(date);u.gap(content,18);
        }
        LinearLayout search=u.box(false);u.pad(search,14,0,10,0);
        u.action(search,0xeafff1f6,28,()->openApps(true));
        search.addView(u.glyph(R.drawable.ic_search,WINE),u.lp(22,22));u.gap(search,12);
        search.addView(u.text("Buscar no Sakura",16,INK,"sans-serif-medium"),new LinearLayout.LayoutParams(0,WRAP,1));
        search.addView(u.glyph(R.drawable.ic_chevron_right,WINE),u.lp(18,18));
        content.addView(search,u.lp(FULL,56));u.gap(content,16);
        if(prefs.getBoolean("media",true)){
            media=new NowPlaying(this,u,accent,surface,widgetHost,widgetManager,prefs);
            content.addView(media.view,u.lp(FULL,WRAP));if(resumed)media.start();u.gap(content,16);
        }
        LinearLayout card=u.box(true);u.pad(card,8,10,8,10);card.setBackground(u.shape(0xeafff1f6,28,0));
        LinearLayout title=u.box(false);u.pad(title,10,0,4,0);
        title.addView(u.text("Favoritos",16,INK,"sans-serif-medium"),new LinearLayout.LayoutParams(0,WRAP,1));
        title.addView(u.iconButton(R.drawable.ic_layout_grid,"Todos os apps",WINE,0,20,()->openApps(false)),u.lp(48,48));
        card.addView(title);
        rail=u.box(true);card.addView(rail,u.lp(FULL,WRAP));content.addView(card,u.lp(FULL,WRAP));
        drawRail();
        homeChoice=u.pill("Definir como tela inicial",accent,INK,this::chooseHome);
        u.gap(content,8);content.addView(homeChoice,u.lp(FULL,48));updateHomeChoice();
        LinearLayout bottom=u.box(true);u.pad(bottom,12,5,12,6);
        bottom.setBackground(u.shape(0xeefff1f6,28,0));
        View handle=new View(this);handle.setBackground(u.shape(0x668a536f,4,0));
        LinearLayout.LayoutParams hp=u.lp(34,4);hp.gravity=Gravity.CENTER_HORIZONTAL;bottom.addView(handle,hp);
        u.gap(bottom,5);
        LinearLayout dock=u.box(false);
        dock.addView(modernDockItem(R.drawable.ic_layout_grid,"Apps",()->openApps(false)),new LinearLayout.LayoutParams(0,u.dp(60),1));
        dock.addView(modernDockItem(R.drawable.ic_search,"Busca",()->openApps(true)),new LinearLayout.LayoutParams(0,u.dp(60),1));
        dock.addView(modernDockItem(R.drawable.ic_panel_left,"Shelf",this::openShelf),new LinearLayout.LayoutParams(0,u.dp(60),1));
        dock.addView(modernDockItem(R.drawable.ic_sliders_horizontal,"Ajustes",this::openSettings),new LinearLayout.LayoutParams(0,u.dp(60),1));
        bottom.addView(dock,u.lp(FULL,WRAP));
        u.place(desktop,bottom,FULL,WRAP,Gravity.BOTTOM,14,0,14,8);
        desktop.setOnLongClickListener(v->{openSettings();return true;});
    }
    private View modernDockItem(int icon,String label,Runnable click){
        LinearLayout b=u.box(true);b.setGravity(Gravity.CENTER);
        b.addView(u.glyph(icon,WINE),u.lp(24,24));u.gap(b,4);
        b.addView(u.text(label,11,INK,"sans-serif-medium"));u.flatAction(b,Color.TRANSPARENT,click);
        b.setContentDescription(label);return b;
    }
    private void drawModernRail(){
        rail.removeAllViews();
        ArrayList<Catalog.Entry> selected=new ArrayList<>();
        for(String k:pins){Catalog.Entry e=entry(k);if(e!=null)selected.add(e);}
        if(selected.isEmpty()){
            ArrayList<Catalog.Entry> ranked=new ArrayList<>(apps);
            ranked.sort((a,b)->Integer.compare(usage.getOrDefault(b.key,0),usage.getOrDefault(a.key,0)));
            for(Catalog.Entry e:ranked){if(selected.size()>=4)break;selected.add(e);}
        }
        if(selected.isEmpty()){TextView t=u.text(loaded?"Nenhum app disponível":"Carregando aplicativos…",14,MUTE,"sans-serif");u.pad(t,12,10,12,16);rail.addView(t);return;}
        int columns=getResources().getConfiguration().screenWidthDp>=600?6:4;
        for(int i=0;i<selected.size();i+=columns){
            LinearLayout row=u.box(false);row.setGravity(Gravity.TOP);
            for(int j=i;j<Math.min(i+columns,selected.size());j++){
                Catalog.Entry e=selected.get(j);View tile=modernAppTile(e,false);
                row.addView(tile,new LinearLayout.LayoutParams(0,u.dp(86),1));
            }
            for(int j=selected.size()-i;j<columns;j++)row.addView(new Space(this),new LinearLayout.LayoutParams(0,1,1));
            rail.addView(row,u.lp(FULL,WRAP));
        }
        TextView hint=u.text("Segure um app para fixar ou remover",12,MUTE,"sans-serif");u.pad(hint,10,5,10,3);rail.addView(hint);
    }
    private View modernAppTile(Catalog.Entry e,boolean recycled){
        LinearLayout tile=u.box(true);tile.setGravity(Gravity.CENTER);u.pad(tile,2,5,2,5);
        ImageView icon=new ImageView(this);icon.setImageDrawable(styledIcon(e));tile.addView(icon,u.lp(44,44));u.gap(tile,5);
        TextView label=u.text(e.name,12,INK,"sans-serif");label.setGravity(Gravity.CENTER);u.single(label);tile.addView(label,u.lp(FULL,WRAP));
        if(!recycled){u.flatAction(tile,Color.TRANSPARENT,()->launch(e));tile.setOnLongClickListener(v->{pinDialog(e);return true;});}
        tile.setContentDescription(e.name);return tile;
    }
    private void openAssistant(){
        Intent intent=new Intent(Intent.ACTION_ASSIST);
        try{startActivity(intent);}catch(ActivityNotFoundException|SecurityException ex){
            external(new Intent(Settings.ACTION_VOICE_INPUT_SETTINGS));
        }
    }
    private void openShelf(){
        panel("shelf","Shelf",R.drawable.ic_panel_left);
        LinearLayout body=scrollingContent();
        body.addView(u.commandRow(R.drawable.ic_search,"Busca inteligente","Busca local por nome e categoria",()->openApps(true)));
        body.addView(u.commandRow(R.drawable.ic_heart,"Assistente do Android","Abrir o assistente configurado no aparelho",this::openAssistant));
        body.addView(u.commandRow(R.drawable.ic_terminal,"Terminal","Abrir integração Termux",this::openTerm));
        body.addView(u.commandRow(R.drawable.ic_image,"Papel de parede","Escolher no Android",this::chooseWallpaper));
        body.addView(u.commandRow(R.drawable.ic_sliders_horizontal,"Ajustes do Android","Abrir configurações do sistema",()->external(new Intent(Settings.ACTION_SETTINGS))));
        body.addView(u.commandRow(R.drawable.ic_palette,"Aparência","Personalizar o Sakura",this::openSettings));
    }
    private View shortcut(String label,android.graphics.drawable.Drawable icon,Runnable action) {
        LinearLayout item=u.box(true);item.setGravity(Gravity.CENTER);u.pad(item,1,5,1,5);
        ImageView image=new ImageView(this);image.setImageDrawable(icon);item.addView(image,u.lp(40,40));u.gap(item,4);
        TextView name=u.text(label,12,Color.WHITE,"sans-serif-medium");name.setGravity(Gravity.CENTER);name.setMaxLines(2);name.setEllipsize(TextUtils.TruncateAt.END);name.setShadowLayer(u.dp(2.8f),0,u.dp(1),0xff4a2035);u.pad(name,2,1,2,1);item.addView(name,u.lp(FULL,WRAP));
        u.action(item,0,0,action);item.setContentDescription(label);return item;
    }
    private android.graphics.drawable.Drawable styledIcon(Catalog.Entry item){
        android.graphics.drawable.Drawable supplied=iconPack.icon(item.key);
        if(supplied!=null)return supplied;
        android.graphics.drawable.Drawable d=catalog.icon(this,item).mutate();
        if(prefs.getBoolean("pink_icons",!modern()))d.setColorFilter(pinkFilter);else d.clearColorFilter();
        return d;
    }
    private void chooseIconPack(){
        final ArrayList<IconPack.Option> packs=IconPack.installed(this);
        String[] labels=new String[packs.size()+2];
        labels[0]="Automático (pacote rosa instalado)";labels[1]="Sem pacote externo";
        for(int i=0;i<packs.size();i++)labels[i+2]=packs.get(i).label;
        String current=prefs.getString("icon_pack","auto");
        int selected=current.equals("auto")?0:current.isEmpty()?1:-1;
        for(int i=0;i<packs.size();i++)if(current.equals(packs.get(i).pkg))selected=i+2;
        new AlertDialog.Builder(this).setTitle("Pacote de ícones").setSingleChoiceItems(labels,selected,(dialog,index)->{
            String pkg=index==0?"auto":index==1?"":packs.get(index-2).pkg;
            prefs.edit().putString("icon_pack",pkg).apply();dialog.dismiss();
            iconPack=IconPack.empty();loadApps();openSettings();
        }).setNeutralButton("Ver pacotes rosa",(d,w)->external(new Intent(Intent.ACTION_VIEW,Uri.parse("https://play.google.com/store/apps/details?id=com.panotogomo.pink")))).setNegativeButton("Cancelar",null).show();
    }
    private void updateHomeChoice(){if(homeChoice!=null)homeChoice.setVisibility(getSystemService(RoleManager.class).isRoleHeld(RoleManager.ROLE_HOME)?View.GONE:View.VISIBLE);}
    private void drawRail() {
        if(rail==null)return;
        if(modern()){drawModernRail();return;}
        rail.removeAllViews();
        ArrayList<View> shortcuts=new ArrayList<>();
        shortcuts.add(shortcut("Aplicativos",getDrawable(R.drawable.sakura_folder),()->openApps(false)));
        shortcuts.add(shortcut("Terminal",getDrawable(R.drawable.sakura_terminal),this::openTerm));
        for(String key:pins){
            Catalog.Entry e=entry(key);if(e==null)continue;
            View v=shortcut(e.name,styledIcon(e),()->launch(e));
            v.setOnLongClickListener(x->{pinDialog(e);return true;});shortcuts.add(v);
        }
        int rows=desktopReady?desktopRows:Math.max(2,shortcuts.size());
        int cols=desktopReady?desktopColumns:1;
        int limit=Math.min(shortcuts.size(),rows*cols);
        for(int col=0;col<cols&&col*rows<limit;col++){
            LinearLayout column=u.box(true);column.setGravity(Gravity.TOP|Gravity.CENTER_HORIZONTAL);
            rail.addView(column,u.lp(CELL_W,FULL));
            for(int i=col*rows;i<Math.min((col+1)*rows,limit);i++)column.addView(shortcuts.get(i),u.lp(FULL,CELL_H));
        }
    }
    private void positionMedia(View window,View handle){
        final FrameLayout area=desktop;
        final boolean[] dragging={false};
        final float[] start={0f,0f,0f,0f};
        final Runnable restore=()->{
            if(dragging[0]||window.getWidth()==0||area.getWidth()==0||area.getHeight()==0)return;
            float maxX=Math.max(0,area.getWidth()-window.getWidth()-u.dp(5));
            float maxY=Math.max(0,area.getHeight()-window.getHeight()-u.dp(58));
            window.setX(maxX*prefs.getFloat("media_x",.90f));
            window.setY(maxY*prefs.getFloat("media_y",.67f));
        };
        area.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,orr,ob)->{
            if(r-l!=orr-ol||b-t!=ob-ot)area.post(restore);
        });
        window.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,orr,ob)->{
            if(r-l!=orr-ol||b-t!=ob-ot)area.post(restore);
        });
        area.post(restore);
        handle.setContentDescription("Arraste para mover a janela de mídia");
        handle.setOnTouchListener((v,event)->{
            int action=event.getActionMasked();
            if(action==MotionEvent.ACTION_DOWN){
                dragging[0]=true;start[0]=event.getRawX();start[1]=event.getRawY();start[2]=window.getX();start[3]=window.getY();
                return true;
            }
            if(action==MotionEvent.ACTION_MOVE&&dragging[0]){
                float maxX=Math.max(0,area.getWidth()-window.getWidth()-u.dp(5));
                float maxY=Math.max(0,area.getHeight()-window.getHeight()-u.dp(58));
                window.setX(Math.max(0,Math.min(maxX,start[2]+event.getRawX()-start[0])));
                window.setY(Math.max(0,Math.min(maxY,start[3]+event.getRawY()-start[1])));
                return true;
            }
            if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL){
                dragging[0]=false;
                float maxX=Math.max(1,area.getWidth()-window.getWidth()-u.dp(5));
                float maxY=Math.max(1,area.getHeight()-window.getHeight()-u.dp(58));
                prefs.edit().putFloat("media_x",Math.max(0f,Math.min(1f,window.getX()/maxX))).putFloat("media_y",Math.max(0f,Math.min(1f,window.getY()/maxY))).apply();
                if(action==MotionEvent.ACTION_UP)v.performClick();return true;
            }
            return false;
        });
        handle.setClickable(true);
    }
    private Catalog.Entry entry(String key) {for (Catalog.Entry a:apps) if(a.key.equals(key))return a;return null;}
    private void pinDialog(Catalog.Entry item) {
        boolean exists=pins.contains(item.key);
        new AlertDialog.Builder(this).setTitle(item.name)
            .setItems(new String[]{exists?"Remover da área de trabalho":"Adicionar à área de trabalho","Informações do app"},(d,which)->{
                if(which==1) {external(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+item.info.activityInfo.packageName)));return;}
                pins.removeIf(key->entry(key)==null);
                if(exists)pins.remove(item.key);
                else if(modern()||!desktopReady||pins.size()+2<desktopRows*desktopColumns)pins.add(item.key);
                else {toast("Área de trabalho cheia. Remova um atalho para adicionar outro.");return;}
                savePins();drawRail();if(page.equals("apps"))refreshApps();
            }).show();
    }
    private void launch(Catalog.Entry item) {
        ComponentName component=ComponentName.unflattenFromString(item.key);
        if(component==null){toast("Atalho inválido. Atualizando aplicativos.");loadApps();return;}
        String pkg=component.getPackageName();
        if(modern()){int count=Math.min(100000,usage.getOrDefault(item.key,0)+1);usage.put(item.key,count);prefs.edit().putInt("usage:"+item.key,count).apply();if(pins.isEmpty())drawRail();}
        android.content.pm.LauncherApps launcher=getSystemService(android.content.pm.LauncherApps.class);
        android.os.UserHandle user=android.os.Process.myUserHandle();
        keyboardOff();
        // Use the platform launcher API for the exact selected entry, including activity aliases.
        try{
            if(launcher!=null&&launcher.isActivityEnabled(component,user)){
                launcher.startMainActivity(component,user,null,null);closeSheet(false);return;
            }
        }catch(RuntimeException e){android.util.Log.w("SakuraLaunch","LauncherApps: "+pkg,e);}
        try{
            Intent intent=getPackageManager().getLaunchIntentForPackage(pkg);
            if(intent!=null){intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);startActivity(intent);closeSheet(false);return;}
        }catch(RuntimeException e){android.util.Log.w("SakuraLaunch","Package launch: "+pkg,e);}
        try{
            Intent intent=new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .setComponent(component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);closeSheet(false);return;
        }catch(RuntimeException e){android.util.Log.w("SakuraLaunch","Explicit launch: "+pkg,e);}
        if(launcher!=null)try{
            for(android.content.pm.LauncherActivityInfo info:launcher.getActivityList(pkg,user)){
                try{launcher.startMainActivity(info.getComponentName(),user,null,null);closeSheet(false);return;}
                catch(RuntimeException ignored){}
            }
        }catch(RuntimeException ignored){}
        toast("Não foi possível abrir "+item.name+". Confira se está instalado e ativado.");
        loadApps();
    }
    private boolean external(Intent intent) {
        try {startActivity(intent);return true;}
        catch(ActivityNotFoundException|SecurityException e) {toast("O Android não encontrou um app disponível para essa ação.");return false;}
    }
    private void toast(String s){Toast.makeText(this,s,Toast.LENGTH_SHORT).show();}
    private void keyboardOff(){
        if(getCurrentFocus()!=null)getSystemService(InputMethodManager.class).hideSoftInputFromWindow(getCurrentFocus().getWindowToken(),0);
    }
    private void closeSheet(){closeSheet(true);}
    private void closeSheet(boolean animate){
        if(page.equals("term")&&input!=null)draft=input.getText().toString();
        FrameLayout old=overlay;LinearLayout oldSheet=sheet;
        boolean wasCenter=centerPage();
        overlay=null;page="home";keyboardOff();applyStatusBar();
        if(old!=null){
            if(oldSheet!=null)oldSheet.animate().cancel();
            if(animate&&oldSheet!=null&&android.animation.ValueAnimator.areAnimatorsEnabled()){
                old.setOnClickListener(null);
                oldSheet.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
                oldSheet.animate().alpha(0f).translationY(u.dp(wasCenter?-18:10)).setDuration(MOTION)
                    .setInterpolator(new android.view.animation.AccelerateInterpolator()).withEndAction(()->safe.removeView(old)).start();
            }else safe.removeView(old);
        }
        desktop.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
    }
    private void panel(String id,String title,int icon) {
        closeSheet(false);page=id;applyStatusBar();
        desktop.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        overlay=new FrameLayout(this);safe.addView(overlay);
        overlay.setBackgroundColor(Color.TRANSPARENT);overlay.setOnClickListener(v->closeSheet());
        sheet=u.box(true);sheet.setClickable(true);sheet.setFocusableInTouchMode(true);
        sheet.setBackground(u.shape(modern()?0xfffff4f8:surface,modern()?28:0,modern()?0:WINE));u.pad(sheet,modern()?12:5,modern()?12:5,modern()?12:5,5);
        FrameLayout.LayoutParams p=u.frame(FULL,FULL,Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL);
        int available=getResources().getConfiguration().screenWidthDp;
        if(available>548)p.width=u.dp(516);
        p.setMargins(u.dp(modern()?0:7),u.dp(modern()?4:16),u.dp(modern()?0:7),u.dp(modern()?0:59));overlay.addView(sheet,p);sheet.requestFocus();
        if(android.animation.ValueAnimator.areAnimatorsEnabled()){sheet.setAlpha(.65f);sheet.setTranslationY(u.dp(12));sheet.animate().alpha(1f).translationY(0f).setDuration(MOTION).setInterpolator(new android.view.animation.DecelerateInterpolator()).start();}
        LinearLayout head=u.box(false);u.pad(head,7,0,3,0);head.setBackground(modern()?u.shape(Color.TRANSPARENT,0,0):u.titleBar(accent));
        head.addView(u.glyph(icon,WINE),u.lp(22,22));u.gap(head,10);
        head.addView(u.text(modern()?title:title+" — Sakura",modern()?25:17,INK,"sans-serif-medium"),new LinearLayout.LayoutParams(0,WRAP,1));
        head.addView(u.iconButton(R.drawable.ic_x,"Fechar",INK,surface,17,this::closeSheet),u.lp(42,42));
        sheet.addView(head,u.lp(FULL,44));u.gap(sheet,5);
    }
    private void openApps(boolean type){
        panel("apps","Aplicativos",R.drawable.ic_layout_grid);
        LinearLayout search=u.box(false);search.setBackground(u.shape(MILK,15,BORDER));u.pad(search,12,0,8,0);
        search.addView(u.glyph(R.drawable.ic_search,MUTE),u.lp(19,19));u.gap(search,9);
        query=new EditText(this);query.setSingleLine();query.setHint(modern()?"Buscar apps, música, estudos…":"Buscar aplicativo");query.setContentDescription("Buscar aplicativo");
        query.setTextSize(16);query.setTextColor(INK);query.setHintTextColor(MUTE);query.setBackgroundColor(Color.TRANSPARENT);
        query.setImeOptions(EditorInfo.IME_ACTION_SEARCH);search.addView(query,u.flex(false));sheet.addView(search,u.lp(FULL,52));
        LinearLayout tabs=u.box(false);u.pad(tabs,0,5,0,5);
        allTab=u.pill("Todos",accent,INK,()->{filter="all";refreshApps();});
        pinTab=u.pill("Na home",accent,INK,()->{filter="pins";refreshApps();});
        tabs.addView(allTab,u.lp(WRAP,48));u.gap(tabs,5);tabs.addView(pinTab,u.lp(WRAP,48));sheet.addView(tabs);
        AbsListView list;
        if(modern()){
            GridView grid=new GridView(this);grid.setNumColumns(getResources().getConfiguration().screenWidthDp>=600?6:4);
            grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);grid.setVerticalSpacing(u.dp(7));grid.setHorizontalSpacing(u.dp(2));grid.setClipToPadding(false);u.pad(grid,0,6,0,8);list=grid;
        }else{
            ListView old=new ListView(this);old.setDivider(null);old.setDividerHeight(0);list=old;
        }
        drawerList=list;list.setFastScrollEnabled(false);
        list.setCacheColorHint(Color.TRANSPARENT);list.setVerticalScrollBarEnabled(false);
        TextView empty=u.text("",15,MUTE,"sans-serif");empty.setGravity(Gravity.CENTER);empty.setTag("empty");
        LinearLayout scrolling=u.box(false);sheet.addView(scrolling,u.flex(true));
        FrameLayout space=new FrameLayout(this);scrolling.addView(space,u.flex(false));space.addView(empty);space.addView(list);list.setEmptyView(empty);
        alphabet=new AlphabetIndex(this);scrolling.addView(alphabet,u.lp(32,FULL));
        adapter=new AppList();list.setAdapter(adapter);filter="all";refreshApps();
        query.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s,int st,int n,int after){}
            public void afterTextChanged(Editable s){}
            public void onTextChanged(CharSequence s,int st,int before,int n){refreshApps();}
        });
        list.setOnItemClickListener((a,v,pos,key)->launch(adapter.visible.get(pos)));
        list.setOnItemLongClickListener((a,v,pos,key)->{pinDialog(adapter.visible.get(pos));return true;});
        query.setOnEditorActionListener((v,action,e)->{if(adapter.visible.size()==1)launch(adapter.visible.get(0));else keyboardOff();return true;});
        if(type){query.requestFocus();query.post(()->{if(page.equals("apps"))getSystemService(InputMethodManager.class).showSoftInput(query,InputMethodManager.SHOW_IMPLICIT);});}
    }
    private void refreshApps(){
        if(adapter==null||query==null)return;
        String term=Catalog.normalize(query.getText().toString());
        adapter.visible.clear();
        for(Catalog.Entry e:apps)if((filter.equals("all")||pins.contains(e.key))&&(modern()?smartScore(e,term)>0:e.search.contains(term)))adapter.visible.add(e);
        if(modern()&&!term.isEmpty())adapter.visible.sort((a,b)->Integer.compare(smartScore(b,term),smartScore(a,term)));
        allTab.setSelected(filter.equals("all"));pinTab.setSelected(filter.equals("pins"));
        allTab.setBackgroundTintList(android.content.res.ColorStateList.valueOf(allTab.isSelected()?accent:surface));
        pinTab.setBackgroundTintList(android.content.res.ColorStateList.valueOf(pinTab.isSelected()?accent:surface));
        TextView empty=sheet.findViewWithTag("empty");
        if(empty!=null)empty.setText(!loaded?"Lendo os apps…":!term.isEmpty()?"Nenhum aplicativo encontrado.":filter.equals("pins")?"Seus atalhos da home aparecem aqui. Segure um aplicativo em Todos para fixá-lo.":"Nenhum aplicativo disponível neste perfil.");
        adapter.notifyDataSetChanged();if(alphabet!=null)alphabet.invalidate();
    }
    // Offline search: no model, network, usage permission or external account required.
    private int smartScore(Catalog.Entry e,String term){
        if(term.isEmpty())return 1;
        String q=term;
        if(q.startsWith("abrir "))q=q.substring(6).trim();
        else if(q.startsWith("abra "))q=q.substring(5).trim();
        if(q.isEmpty())return 1;
        if(e.search.equals(q))return 100;
        if(e.search.startsWith(q))return 80;
        if(e.search.contains(q))return 60;
        String pkg=e.info.activityInfo.packageName.toLowerCase(Locale.ROOT);
        if(pkg.contains(q))return 40;
        int category=-1;
        if("musica".equals(q)||"audio".equals(q)||"player".equals(q))category=android.content.pm.ApplicationInfo.CATEGORY_AUDIO;
        else if("video".equals(q)||"filmes".equals(q))category=android.content.pm.ApplicationInfo.CATEGORY_VIDEO;
        else if("jogos".equals(q))category=android.content.pm.ApplicationInfo.CATEGORY_GAME;
        else if("redes sociais".equals(q)||"social".equals(q))category=android.content.pm.ApplicationInfo.CATEGORY_SOCIAL;
        else if("estudos".equals(q)||"produtividade".equals(q))category=android.content.pm.ApplicationInfo.CATEGORY_PRODUCTIVITY;
        else if("fotos".equals(q)||"camera".equals(q))category=android.content.pm.ApplicationInfo.CATEGORY_IMAGE;
        if(category>=0&&e.info.activityInfo.applicationInfo.category==category)return 30;
        if(q.length()>=3){
            int pos=0;for(int i=0;i<e.search.length()&&pos<q.length();i++)if(e.search.charAt(i)==q.charAt(pos))pos++;
            if(pos==q.length())return 10;
        }
        return 0;
    }
    final class AppList extends BaseAdapter {
        final ArrayList<Catalog.Entry> visible=new ArrayList<>();
        public int getCount(){return visible.size();}
        public Object getItem(int i){return visible.get(i);}
        public long getItemId(int i){return i;}
        public View getView(int i,View recycle,android.view.ViewGroup parent) {
            if(modern()){
                Catalog.Entry e=visible.get(i);
                LinearLayout tile=(LinearLayout)recycle;
                if(tile==null){tile=(LinearLayout)modernAppTile(e,true);tile.setLayoutParams(new AbsListView.LayoutParams(FULL,u.dp(88)));}
                else{((ImageView)tile.getChildAt(0)).setImageDrawable(styledIcon(e));((TextView)tile.getChildAt(2)).setText(e.name);tile.setContentDescription(e.name);}
                return tile;
            }
            LinearLayout row=(LinearLayout)recycle;
            if(row==null) {
                row=u.box(false);u.pad(row,7,0,0,0);row.setMinimumHeight(u.dp(56));row.setLayoutParams(new AbsListView.LayoutParams(FULL,u.dp(56)));
                row.addView(new ImageView(HomeActivity.this),u.lp(34,34));u.gap(row,13);
                TextView label=u.text("",16,INK,"sans-serif");u.single(label);
                row.addView(label,new LinearLayout.LayoutParams(0,WRAP,1));
                ImageButton pin=new ImageButton(HomeActivity.this);u.pad(pin,12,12,12,12);
                pin.setScaleType(ImageView.ScaleType.CENTER_INSIDE);pin.setBackgroundColor(Color.TRANSPARENT);
                pin.setFocusable(false);pin.setFocusableInTouchMode(false);row.setDescendantFocusability(android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS);row.addView(pin,u.lp(48,48));
            }
            Catalog.Entry e=visible.get(i);
            ((ImageView)row.getChildAt(0)).setImageDrawable(styledIcon(e));
            ((TextView)row.getChildAt(2)).setText(e.name);
            row.setOnClickListener(v->launch(e));
            row.setOnLongClickListener(v->{pinDialog(e);return true;});
            ImageButton pin=(ImageButton)row.getChildAt(3);pin.setImageResource(R.drawable.ic_pin);
            pin.setColorFilter(pins.contains(e.key)?0xffaa245d:0xff876c77);
            pin.setContentDescription("Opções de "+e.name);pin.setOnClickListener(v->pinDialog(e));
            return row;
        }
    }
    final class AlphabetIndex extends View {
        final android.graphics.Paint paint=new android.graphics.Paint(3);
        final String letters="#ABCDEFGHIJKLMNOPQRSTUVWXYZ";
        char active=0;
        AlphabetIndex(Context c){super(c);setContentDescription("Índice alfabético: deslize para localizar aplicativos");setFocusable(false);}
        @Override protected void onDraw(android.graphics.Canvas canvas){
            super.onDraw(canvas);
            float step=getHeight()/27f;
            paint.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
            paint.setTextSize(Math.min(u.dp(12),step*.83f));paint.setTextAlign(android.graphics.Paint.Align.CENTER);
            for(int i=0;i<27;i++){
                char letter=letters.charAt(i);float cy=step*(i+.5f);
                if(active==letter){paint.setColor(accent);canvas.drawCircle(getWidth()/2f,cy,Math.min(getWidth()/2f-1,step*.49f),paint);}
                paint.setColor(active==letter?WINE:MUTE);
                canvas.drawText(String.valueOf(letter),getWidth()/2f,cy-(paint.ascent()+paint.descent())/2,paint);
            }
        }
        @Override public boolean onTouchEvent(MotionEvent e){
            int action=e.getActionMasked();
            if(action==MotionEvent.ACTION_DOWN||action==MotionEvent.ACTION_MOVE){
                getParent().requestDisallowInterceptTouchEvent(true);
                int index=Math.max(0,Math.min(26,(int)(e.getY()*27/Math.max(1,getHeight()))));
                char target=letters.charAt(index);
                if(active!=target){active=target;invalidate();jump(target);}
                return true;
            }
            if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL){active=0;invalidate();getParent().requestDisallowInterceptTouchEvent(false);if(action==MotionEvent.ACTION_UP)performClick();return true;}
            return true;
        }
        @Override public boolean performClick(){super.performClick();return true;}
        void jumpTo(int pos){if(drawerList instanceof ListView)((ListView)drawerList).setSelectionFromTop(pos,0);else drawerList.setSelection(pos);}
        void jump(char target){
            if(adapter==null||drawerList==null)return;
            int fallback=-1;
            for(int i=0;i<adapter.visible.size();i++){
                String name=adapter.visible.get(i).search;
                char letter=name.isEmpty()?'#':Character.toUpperCase(name.charAt(0));
                if(letter<'A'||letter>'Z')letter='#';
                if(letter==target){jumpTo(i);return;}
                if(fallback<0&&letter>target)fallback=i;
            }
            if(fallback>=0)jumpTo(fallback);
        }
    }
    private LinearLayout scrollingContent(){
        ScrollView scroll=new ScrollView(this);scroll.setFillViewport(false);sheet.addView(scroll,u.flex(true));
        LinearLayout body=u.box(true);scroll.addView(body);return body;
    }
    private void openCenter(boolean quick){
        panel(quick?"quick":"notices",quick?"Controles rápidos":"Notificações",quick?R.drawable.ic_sliders_horizontal:R.drawable.ic_sakura_bell);
        // A center occupies the entire app surface, not a floating desktop window.
        FrameLayout.LayoutParams full=new FrameLayout.LayoutParams(FULL,FULL,Gravity.TOP);
        sheet.setLayoutParams(full);sheet.setPadding(0,0,0,0);sheet.setBackgroundColor(surface);
        overlay.setBackgroundColor(surface);overlay.setOnClickListener(null);
        // Drop from the top, with the same 90 ms animation budget as other windows.
        sheet.animate().cancel();
        if(android.animation.ValueAnimator.areAnimatorsEnabled()){
            sheet.setAlpha(.7f);sheet.setTranslationY(-u.dp(12));
            sheet.animate().alpha(1f).translationY(0f).setDuration(MOTION).setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
        }else{sheet.setAlpha(1f);sheet.setTranslationY(0);}
        LinearLayout body=scrollingContent();u.pad(body,8,5,8,8);
        new ControlCenter(this,u,accent,surface).populate(body,quick);
    }
    private void openSettings(){
        panel("settings","Aparência",R.drawable.ic_sliders_horizontal);
        LinearLayout body=scrollingContent();u.gap(body,7);
        body.addView(u.commandRow(R.drawable.ic_layout_grid,"Estilo da home",modern()?"Moderno · toque para usar o clássico":"Clássico · toque para usar o moderno",()->{prefs.edit().putBoolean("modern_home",!modern()).apply();showHome();openSettings();}));
        LinearLayout palette=u.box(true);u.pad(palette,14,15,14,12);palette.setBackground(u.shape(MILK,17,BORDER));
        palette.addView(u.text("Cor do painel",17,INK,"sans-serif-medium"));u.gap(palette,10);
        boolean berry=prefs.getBoolean("berry",false);
        LinearLayout choices=u.box(false);
        TextView light=u.pill("Pétala",berry?surface:INK,berry?INK:MILK,()->selectColor(false));
        TextView deep=u.pill("Framboesa",berry?INK:surface,berry?MILK:INK,()->selectColor(true));
        light.setSelected(!berry);deep.setSelected(berry);choices.addView(light,u.lp(WRAP,48));u.gap(choices,6);choices.addView(deep,u.lp(WRAP,48));
        palette.addView(choices);body.addView(palette);u.gap(body,8);
        body.addView(u.commandRow(R.drawable.ic_image,"Papel de parede","Escolher no Android",this::chooseWallpaper));
        body.addView(u.commandRow(R.drawable.ic_sliders_horizontal,"Central Sakura","Abrir controles rápidos",()->openCenter(true)));
        body.addView(u.commandRow(R.drawable.ic_sakura_bell,"Central de notificações","Abrir atalhos de notificações",()->openCenter(false)));
        body.addView(u.commandRow(R.drawable.ic_panel_left,"Gestos no topo",modern()?"Modo moderno utiliza a barra nativa do crDroid":prefs.getBoolean("control_center",true)?"Ativos · barra do sistema oculta na home":"Desativados · barra original visível",()->{prefs.edit().putBoolean("control_center",!prefs.getBoolean("control_center",true)).apply();openSettings();}));
        body.addView(u.commandRow(R.drawable.ic_clock_3,"Relógio na área de trabalho",prefs.getBoolean("clock",true)?"Visível · toque para ocultar":"Oculto · toque para mostrar",()->{
            prefs.edit().putBoolean("clock",!prefs.getBoolean("clock",true)).apply();showHome();openSettings();
        }));
        boolean isDefault=getSystemService(RoleManager.class).isRoleHeld(RoleManager.ROLE_HOME);
        body.addView(u.commandRow(R.drawable.ic_house,"Tela inicial padrão",isDefault?"Sakura está ativo":"Escolher o Sakura",this::chooseHome));
        body.addView(u.commandRow(R.drawable.ic_palette,"Pacote de ícones",iconPack.label.isEmpty()?"Selecionar pacote instalado":iconPack.label,this::chooseIconPack));
        body.addView(u.commandRow(R.drawable.ic_palette,"Rosa para ícones ausentes",prefs.getBoolean("pink_icons",!modern())?"Ativo quando não houver ícone no pacote":"Usar ícone original quando faltar",()->{prefs.edit().putBoolean("pink_icons",!prefs.getBoolean("pink_icons",!modern())).apply();showHome();openSettings();}));
        body.addView(u.commandRow(R.drawable.ic_heart,"Quadro de mídia",prefs.getBoolean("media",true)?"Visível · tocar para ocultar":"Oculto · tocar para mostrar",()->{prefs.edit().putBoolean("media",!prefs.getBoolean("media",true)).apply();showHome();openSettings();}));
        body.addView(u.commandRow(R.drawable.ic_layout_grid,"Reposicionar janela de mídia","Restaurar posição inicial",()->{prefs.edit().remove("media_x").remove("media_y").apply();showHome();}));
        body.addView(u.commandRow(R.drawable.ic_settings_2,"Escolher widget de mídia","Usar o widget fornecido pelo seu player",()->{closeSheet();if(media!=null)media.choose();else toast("Ative o quadro de mídia primeiro.");}));
        body.addView(u.commandRow(R.drawable.ic_terminal,"Conexão com Termux","Configurar comandos na home",this::termHelp));
    }
    private void selectColor(boolean berry){prefs.edit().putBoolean("berry",berry).apply();showHome();openSettings();}
    private void chooseHome(){
        RoleManager rm=getSystemService(RoleManager.class);
        if(rm.isRoleAvailable(RoleManager.ROLE_HOME)&&!rm.isRoleHeld(RoleManager.ROLE_HOME)){
            try{startActivityForResult(rm.createRequestRoleIntent(RoleManager.ROLE_HOME),12);return;}
            catch(RuntimeException ignored){}
        }
        external(new Intent(Settings.ACTION_HOME_SETTINGS));
    }
    private void chooseWallpaper(){
        try {startActivity(new Intent(Intent.ACTION_SET_WALLPAPER));}
        catch(ActivityNotFoundException|SecurityException e){
            Intent pick=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*");
            try{startActivityForResult(pick,14);}catch(ActivityNotFoundException missing){toast("Seletor de imagens indisponível.");}
        }
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request==NowPlaying.BIND||request==NowPlaying.CONFIGURE){
            if(media!=null)media.result(request,result,data);
            else if(result!=RESULT_OK){int pending=prefs.getInt("widget_pending",-1);if(pending!=-1)widgetHost.deleteAppWidgetId(pending);prefs.edit().remove("widget_pending").apply();}
            return;
        }
        if(request==12){updateHomeChoice();if(page.equals("settings"))openSettings();}
        if(request==14&&result==RESULT_OK&&data!=null&&data.getData()!=null){
            try{external(WallpaperManager.getInstance(this).getCropAndSetWallpaperIntent(data.getData()));}
            catch(RuntimeException e){toast("O sistema não conseguiu abrir o editor de papel de parede.");}
        }
    }
    private boolean hasTermux(){
        try {getPackageManager().getApplicationInfo(TerminalResult.PKG,0);return true;}
        catch(PackageManager.NameNotFoundException e){return false;}
    }
    private void fullTermux(){
        Intent i=getPackageManager().getLaunchIntentForPackage(TerminalResult.PKG);
        if(i==null) {toast("Instale e abra o Termux para iniciar uma sessão.");return;}external(i);
    }
    private void termHelp(){
        boolean installed=hasTermux();
        AlertDialog.Builder b=new AlertDialog.Builder(this).setTitle("Conectar ao Termux");
        if (!installed){
            b.setMessage("Instale o Termux pelo F-Droid e abra o app uma vez. Depois, volte aqui para conectar o painel.")
                .setPositiveButton("Ver Termux",(d,w)->external(new Intent(Intent.ACTION_VIEW,Uri.parse("https://f-droid.org/packages/com.termux/"))));
        }else{
            b.setMessage("1. No Termux, abra ~/.termux/termux.properties e defina allow-external-apps=true. Rode termux-reload-settings.\n\n2. Autorize o Sakura a executar comandos no Termux. Se o Android já recusou a permissão, ela fica em Apps › Sakura › Permissões.\n\n3. Teste pwd no painel. Cada envio abre um shell novo na sua pasta inicial.")
                .setNeutralButton("Abrir Termux",(d,w)->fullTermux())
                .setPositiveButton("Permissão",(d,w)->{
                    if(checkSelfPermission(TerminalResult.PERMISSION)==PackageManager.PERMISSION_GRANTED)toast("Permissão concedida.");
                    else requestPermissions(new String[]{TerminalResult.PERMISSION},18);
                });
        }
        b.setNegativeButton("Fechar",null).show();
    }
    @Override public void onRequestPermissionsResult(int code,String[] permissions,int[] results){
        super.onRequestPermissionsResult(code,permissions,results);
        if(code==18){if(results.length>0&&results[0]!=PackageManager.PERMISSION_GRANTED)
            toast("Para autorizar depois, abra as permissões do Sakura em Ajustes.");terminalListener.run();}
    }
    private void openTerm(){
        panel("term","Terminal",R.drawable.ic_terminal);
        LinearLayout tools=u.box(false);
        tools.addView(u.pill("Configurar",MILK,INK,this::termHelp),u.lp(WRAP,48));u.gap(tools,6);
        tools.addView(u.pill("Abrir Termux",INK,MILK,this::fullTermux),u.lp(WRAP,48));
        u.grow(tools);
        tools.addView(u.iconButton(R.drawable.ic_trash_2,"Limpar saída",WINE,0,18,()->{TerminalResult.transcript="";updateTerminal();}),u.lp(48,48));
        sheet.addView(tools);u.gap(sheet,8);
        termStatus=u.text("",13,MUTE,"sans-serif-medium");u.pad(termStatus,2,0,2,5);sheet.addView(termStatus);
        log=new ScrollView(this);log.setBackground(u.shape(INK,16,0));u.pad(log,14,12,14,12);
        termOutput=u.text("",14,MILK,"monospace");termOutput.setTextIsSelectable(true);log.addView(termOutput);
        sheet.addView(log,u.flex(true));u.gap(sheet,6);
        abandon=u.pill("Parar de aguardar a resposta",MILK,WINE,TerminalResult::stopWaiting);sheet.addView(abandon,u.lp(FULL,48));
        LinearLayout prompt=u.box(false);prompt.setBackground(u.shape(MILK,15,BORDER));u.pad(prompt,10,2,3,2);
        prompt.addView(u.text("$",19,WINE,"monospace"));u.gap(prompt,5);
        input=new EditText(this);input.setSingleLine(true);input.setTextSize(15);input.setTextColor(INK);input.setHintTextColor(MUTE);
        input.setTypeface(Typeface.MONOSPACE);input.setHint("Comando");input.setContentDescription("Comando do Termux");
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setTypeface(Typeface.MONOSPACE);input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(4096)});
        input.setImeOptions(EditorInfo.IME_ACTION_SEND);input.setBackgroundColor(Color.TRANSPARENT);input.setText(draft);input.setSelection(input.length());
        input.setOnEditorActionListener((v,a,e)->{if(e==null||e.getAction()==KeyEvent.ACTION_DOWN)execute();return true;});
        prompt.addView(input,u.flex(false));
        send=u.iconButton(R.drawable.ic_arrow_up,"Executar comando",MILK,WINE,21,this::execute);prompt.addView(send,u.lp(48,48));
        sheet.addView(prompt,u.lp(FULL,52));updateTerminal();
    }
    private void execute(){
        if(TerminalResult.token!=null)return;
        String cmd=input.getText().toString().trim();if(cmd.isEmpty())return;
        if(!hasTermux()||checkSelfPermission(TerminalResult.PERMISSION)!=PackageManager.PERMISSION_GRANTED){termHelp();return;}
        draft="";input.setText("");TerminalResult.send(this,cmd);
    }
    private void updateTerminal(){
        if(!page.equals("term")||termOutput==null)return;
        boolean waiting=TerminalResult.token!=null;
        termStatus.setText(waiting?"Aguardando resposta do Termux…":!hasTermux()?"Termux ainda não instalado":checkSelfPermission(TerminalResult.PERMISSION)!=PackageManager.PERMISSION_GRANTED?"Permissão de execução pendente":"Comandos avulsos · Termux");
        termOutput.setText(TerminalResult.transcript.isEmpty()?"A saída dos seus comandos aparece aqui.":TerminalResult.transcript);
        send.setEnabled(!waiting);send.setAlpha(waiting?.45f:1f);
        abandon.setVisibility(waiting?View.VISIBLE:View.GONE);
        log.post(()->log.fullScroll(View.FOCUS_DOWN));
    }
}
