package mindustry.ui.dialogs;

import arc.*;
import arc.freetype.FreeTypeFontGenerator.*;
import arc.func.*;
import arc.graphics.*;
import arc.input.*;
import arc.math.*;
import arc.scene.*;
import arc.scene.ui.*;
import arc.scene.ui.TextButton.*;
import arc.scene.ui.layout.*;
import arc.struct.*;
import arc.util.Timer;
import arc.util.*;
import arc.util.Timer.*;
import arc.util.serialization.*;
import mindustry.client.ui.ClientTheme;
import mindustry.*;
import mindustry.client.*;
import mindustry.core.*;
import mindustry.game.EventType.*;
import mindustry.gen.*;
import mindustry.graphics.*;
import mindustry.io.versions.*;
import mindustry.net.*;
import mindustry.net.Packets.*;
import mindustry.ui.*;

import java.net.*;
import java.util.*;

import static mindustry.Vars.*;

public class JoinDialog extends BaseDialog{
    public Seq<Host> communityHosts = new Seq<>();
    static final int favoriteCountOffset = 9_999_999;
    /** Cards are never made narrower than this just to fit another column. */
    static final float minCardWidth = 440f, maxCardWidth = 550f;

    Seq<ServerGroup> tmpServers = new Seq<>();
    public Seq<Server> servers = new Seq<>();
    Dialog add;
    Server renaming;
    Table local = new Table();
    Table remote = new Table();
    Table global = new Table();
    Table hosts = new Table();
    int totalHosts;
    /** Incremented on every refresh so that results of older pings can be ignored. */
    int localRefreshes, communityRefreshes;
    /** Ping results are kept so that searching, sorting and resizing don't need to ping everything again. */
    Seq<Host> localHosts = new Seq<>();
    boolean localDone;
    Seq<ServerGroup> communityGroups = new Seq<>();
    ObjectSet<ServerGroup> pingedGroups = new ObjectSet<>();
    Seq<CommunityResult> communityResults = new Seq<>();
    ObjectMap<ServerGroup, Table[]> groupTables = new ObjectMap<>();
    @Nullable Element noResults;
    boolean showHidden;
    TextButtonStyle style;
    Task fontIgnoreDirtyTask;

    String lastIp;
    @Nullable public Host lastHost;
    int lastPort, lastColumns = -1;
    float lastWidth = -1f;
    Task ping;
    private static boolean beList = Version.type.equals("bleeding-edge") || Vars.forceBeServers, fetchingCommunityServersErrored;
    public static Runnable onCommunityFetch; // This is jank, I know.

    String serverSearch = "";
    boolean sortPing = true;

    public JoinDialog(){
        super("@joingame");

        makeButtonOverlay();

        style = new TextButtonStyle(){{
            over = Styles.flatOver;
            font = Fonts.def;
            fontColor = Color.white;
            disabledFontColor = Color.gray;
            down = Styles.flatOver;
            up = Styles.black5;
        }};

        loadServers();

        addCloseListener();

        add = new BaseDialog("@joingame.title");
        add.cont.add("@joingame.ip").padRight(5f).left();

        TextField field = add.cont.field(Core.settings.getString("ip"), text -> {
            Core.settings.put("ip", text);
        }).size(320f, 54f).maxTextLength(100).get();

        add.cont.row();
        add.buttons.defaults().size(140f, 60f).pad(4f);
        add.buttons.button("@cancel", add::hide);
        add.buttons.button("@ok", () -> {
            if(renaming == null){
                Server server = new Server();
                server.setIP(Core.settings.getString("ip"));
                servers.add(server);
                renaming = server;
            }else{
                renaming.setIP(Core.settings.getString("ip"));
            }
            saveServers();
            setupRemote();
            refreshServer(renaming);
            add.hide();
        }).disabled(b -> Core.settings.getString("ip").isEmpty() || net.active());

        add.shown(() -> {
            add.title.setText(renaming != null ? "@server.edit" : "@server.add");
            if(renaming != null){
                field.setText(renaming.displayIP());
            }
        });

        keyDown(KeyCode.f5, this::refreshAll);

        shown(() -> {
            setup();
            refreshAll();

            if(!steam){
                Core.app.post(() -> Core.settings.getBoolOnce("joininfo", () -> ui.showInfo("@join.info")));
            }
        });

        onResize(() -> {
            //hosts are cached, so this only has to rebuild the UI
            if(lastColumns != columns() || !Mathf.equal(lastWidth, availableWidth())){
                setup();
                rebuildLocal();
                rebuildCommunity();
            }
        });
    }

    void refreshAll(){
        refreshLocal();
        refreshRemote();
        if(Core.settings.getBool("communityservers", true)){
            refreshCommunity();
        }
    }

    void setupButtons(){
        buttons.clearChildren();

        //mobile players don't get information >:(
        boolean infoButton = !steam && !mobile;
        boolean narrow = narrow();

        Runnable listButton = () -> buttons.button("", () -> {
            beList ^= true;
            defaultServers.clear();
            fetchedServers = false; //otherwise the newly fetched list is ignored
            fetchServers(beList ? serverJsonBeURLs : serverJsonURLs, 0, true);
        }).update(b -> b.setText("Use " + (beList ? "v8" : "BE") + " server list")).wrapLabel(false).size(230f, 64f);

        if(narrow){
            //not enough space for a single row
            float width = Math.min((availableWidth() - (infoButton ? 70f : 0f)) / 2f - 10f, 210f);
            listButton.run();
            buttons.getCells().peek().colspan(infoButton ? 3 : 2);
            buttons.row();
            buttons.button("@back", Icon.left, this::hide).size(width, 64f);
            buttons.button("@server.add", Icon.add, this::showAdd).size(width, 64f);
        }else{
            if(infoButton) buttons.add().width(60f);
            buttons.add().growX().width(-1);
            listButton.run();
            buttons.button("@back", Icon.left, this::hide).size(210f, 64f);
            buttons.button("@server.add", Icon.add, this::showAdd).size(210f, 64f);
            buttons.add().growX().width(-1);
        }
        if(infoButton) buttons.button("?", () -> ui.showInfo("@join.info")).size(60f, 64f);
    }

    void showAdd(){
        renaming = null;
        add.show();
    }

    void setupRemote(){
        remote.clear();

        for(Server server : servers){
            //why are java lambdas this bad
            Button[] buttons = {null};

            Button button = buttons[0] = remote.button(b -> {}, style, () -> {
                if(!buttons[0].childrenPressed()){
                    if(server.lastHost != null){
                        Events.fire(new ClientPreConnectEvent(server.lastHost));
                        safeConnect(server.lastHost.address, server.lastHost.port, server.lastHost.version);
                    }else{
                        connect(server.ip, server.port);
                    }
                }
            }).width(targetWidth()).growY().top().left().pad(4f).get();

            if(remote.getChildren().size % columns() == 0){
                remote.row();
            }

            Table inner = new Table(Tex.whiteui);
            inner.setColor(ClientTheme.card()); // Client related

            button.clearChildren();
            button.add(inner).growX();

            inner.add("[accent]" + server.displayIP()).left().padLeft(10f).wrap().style(Styles.outlineLabel).growX();

            inner.button(Icon.upOpen, Styles.emptyi, () -> {
                moveRemote(server, -1);

            }).margin(3f).pad(2).padTop(6f).top().right();

            inner.button(Icon.downOpen, Styles.emptyi, () -> {
                moveRemote(server, +1);

            }).margin(3f).pad(2).padTop(6f).top().right();

            inner.button(Icon.refresh, Styles.emptyi, () -> {
                refreshServer(server);
            }).margin(3f).pad(2).padTop(6f).top().right();

            inner.button(Icon.pencil, Styles.emptyi, () -> {
                renaming = server;
                add.show();
            }).margin(3f).pad(2).padTop(6f).top().right();

            inner.button(Icon.trash, Styles.emptyi, () -> {
                ui.showConfirm("@confirm", "@server.delete", () -> {
                    servers.remove(server, true);
                    saveServers();
                    setupRemote();
                });
            }).margin(3f).pad(2).padTop(6).top().right();

            button.row();

            server.content = button.table(t -> {}).grow().get();
            buildContent(server);
        }
    }

    void moveRemote(Server server, int sign){
        int index = servers.indexOf(server);

        if(index + sign < 0) return;
        if(index + sign > servers.size - 1) return;

        servers.remove(index);
        servers.insert(index + sign, server);

        saveServers();
        setupRemote();
    }

    void refreshRemote(){
        for(Server server : servers){
            refreshServer(server);
        }
    }

    void refreshServer(Server server){
        int id = ++server.pingId;
        server.pinging = true;
        buildContent(server);

        net.pingHost(server.ip, server.port, host -> {
            if(server.pingId != id) return;
            setupServer(server, host);
        }, e -> {
            if(server.pingId != id) return;
            server.pinging = false;
            server.lastHost = null;
            buildContent(server);
        });
    }

    void setupServer(Server server, Host host){
        server.pinging = false;
        server.lastHost = host;
        buildContent(server);
    }

    /** Displays the current state of a saved server. The last known info stays visible while it is being pinged again. */
    void buildContent(Server server){
        Table content = server.content;
        if(content == null) return;
        content.clear();

        if(server.lastHost != null){
            buildServer(server.lastHost, content, false, true);
            return;
        }

        content.background(ClientTheme.enabled() ? Tex.whiteui : Tex.whitePane).setColor(ClientTheme.enabled() ? ClientTheme.pressed : Pal.gray); // Client related
        if(server.pinging){
            content.label(() -> Core.bundle.get("server.refreshing") + Strings.animated(Time.time, 4, 11, ".")).grow().center().labelAlign(Align.center).padBottom(4);
        }else{
            content.add("@host.invalid").grow().center().labelAlign(Align.center);
        }
    }

    void buildServer(Host host, Table content, boolean local, boolean addName){
        content.top().left();
        boolean isBanned = local && Vars.steam && host.description != null && host.description.equals("[banned]");
        String versionString = getVersionString(host) + (isBanned ? "[red] [banned]" : "");
        // FINISHME: (Mar 2024) Reimplement the thing below
//        if(Core.settings.getBool("allowjoinany")){
//            versionString = Core.bundle.format("server.version", host.version, host.versionType);

        float twidth = targetWidth() - 40f;

        content.background(null);

        Color color = ClientTheme.card(); // Client related

        if(addName){
            content.table(Tex.whiteui, t -> {
                t.left();
                t.setColor(color);

                t.add((host.name + "   " + versionString).replace('\n', ' ')).style(Styles.outlineLabel).padLeft(10f).width(twidth).left().ellipsis(true);
            }).growX().height(36f).row();
        }

        content.table(ClientTheme.enabled() ? Tex.whiteui : Tex.whitePane, t -> { // Client related
            t.top().left();
            t.setColor(ClientTheme.enabled() ? ClientTheme.pressed : color);
            if(ClientTheme.enabled()) t.margin(8f);
            t.left();

            if(!host.description.isEmpty() && !isBanned){
                //limit newlines.
                int count = 0;
                StringBuilder result = new StringBuilder(host.description.length());
                for(int i = 0; i < host.description.length(); i++){
                    char c = host.description.charAt(i);
                    if(c == '\n'){
                        count ++;
                        if(count < 3) result.append(c);
                    }else{
                        result.append(c);
                    }
                }
                t.add("[gray]" + result).width(twidth).left().wrap();
                t.row();
            }

            t.add("[lightgray]" + (Core.bundle.format("players" + (host.players == 1 && host.playerLimit <= 0 ? ".single" : ""),
                (host.players == 0 ? "[lightgray]" : "[accent]") + host.players + (host.playerLimit > 0 ? "[lightgray]/[accent]" + host.playerLimit : "")+ "[lightgray]"))).left().row();

            t.add(("[lightgray]" + Core.bundle.format("save.map", host.mapname) + "[lightgray] / " + (host.modeName == null ? host.mode.toString() : host.modeName)).replace('\n', ' ')).width(twidth).left().ellipsis(true).row();

            if(host.ping > 0){
                t.add(Iconc.chartBar + " " + host.ping + "ms" + "   " + host.address + ":" + host.port).style(Styles.outlineLabel).color(ClientTheme.subheading()).left();
            }
        }).growY().growX().left().bottom();
    }

    void setup(){
        local.clear();
        remote.clear();
        global.clear();
        float w = targetWidth();
        lastColumns = columns();
        lastWidth = availableWidth();

        setupButtons();

        hosts.clear();
        //since the buttons are an overlay, make room for that
        hosts.marginBottom(narrow() ? 140f : 70f);

        section(steam ? "@servers.local.steam" : "@servers.local", local, false);
        section("@servers.remote", remote, false);
        if(Core.settings.getBool("communityservers", true)){
            section("@servers.global", global, true);
        }

        ScrollPane pane = new ScrollPane(hosts);
        pane.setFadeScrollBars(false);
        pane.setScrollingDisabled(true, false);

        setupRemote();

        cont.clear();
        cont.table(t -> {
            t.add("@name").padRight(10);
            t.field(Core.settings.getString("name"), text -> {
                player.name(text);
                Core.settings.put("name", text);
            }).grow().pad(8).maxTextLength(maxNameLength);

            ImageButton button = t.button(Tex.whiteui, Styles.squarei, 40, () -> {
                new PaletteDialog().show(color -> {
                    player.color().set(color);
                    Core.settings.put("color-0", color.rgba8888());
                });
            }).size(54f).get();
            button.update(() -> button.getStyle().imageUpColor = player.color());
        }).width(w).height(70f).pad(4);
        cont.row();
        cont.add(pane).width((w + 5) * columns() + 33).pad(0);
        cont.row();
    }

    void section(String label, Table servers, boolean eye){
        Collapser coll = new Collapser(servers, Core.settings.getBool("collapsed-" + label, false));
        coll.setDuration(0.1f);

        hosts.table(name -> {
            name.add(label).pad(10).growX().left().color(ClientTheme.heading());

            if(eye){
                name.button(Icon.chartBar, Styles.emptyi, () -> {
                    sortPing = !sortPing;
                    Core.settings.put("sort-servers-ping", sortPing);
                    rebuildCommunity();
                }).update(i -> i.getStyle().imageUp = (sortPing ? Icon.chartBar : Icon.players))
                    .size(40f).right().padRight(3).tooltip(true, t -> t.background(Styles.black8).margin(4f).label(() -> sortPing ? "@servers.sortping" : "@servers.sortplayers"));

                name.button(Icon.eyeSmall, Styles.emptyi, () -> {
                    showHidden = !showHidden;
                    pingCommunity(); //hidden groups may not have been pinged yet
                    rebuildCommunity();
                }).update(i -> i.getStyle().imageUp = (showHidden ? Icon.eyeSmall : Icon.eyeOffSmall))
                    .size(40f).right().padRight(3).tooltip("@servers.showhidden");
            }

            name.button(Icon.downOpen, Styles.emptyi, () -> {
                coll.toggle(false);
                Core.settings.put("collapsed-" + label, coll.isCollapsed());
            }).update(i -> i.getStyle().imageUp = (!coll.isCollapsed() ? Icon.upOpen : Icon.downOpen)).size(40f).right().padRight(10f);
        }).growX();
        hosts.row();
        hosts.image().growX().pad(5).padLeft(10).padRight(10).height(3).color(ClientTheme.rule());
        hosts.row();
        if(eye){
            hosts.table(t -> {
                t.add("@search").padRight(10);
                t.field(serverSearch, text -> {
                    String search = text.trim().replaceAll(" +", " ").toLowerCase();
                    if(search.equals(serverSearch)) return;
                    serverSearch = search;
                    rebuildCommunity();
                }).grow().pad(8);
                t.button(Icon.refresh, Styles.emptyi, this::refreshCommunity).size(54f);
            }).width((targetWidth() + 5f) * columns()).height(70f).pad(4).row();
        }
        hosts.add(coll).width((targetWidth() + 5f) * columns());
        hosts.row();
    }

    void refreshLocal(){
        int cur = ++localRefreshes;
        localHosts.clear();
        localDone = false;
        rebuildLocal();

        net.discoverServers(host -> {
            if(localRefreshes != cur) return;
            localHosts.add(host);
            addLocalHost(host);
        }, () -> {
            if(localRefreshes != cur) return;
            localDone = true;
            finishLocalHosts();
        });
    }

    void rebuildLocal(){
        totalHosts = 0;

        local.clear();
        local.background(null);
        if(!localDone){
            local.table(Tex.button, t -> t.label(() -> "[accent]" + Core.bundle.get("hosts.discovering.any") + Strings.animated(Time.time, 4, 10f, ".")).pad(10f)).growX();
        }
        localHosts.each(this::addLocalHost);
        if(localDone) finishLocalHosts();
    }

    /** Pings all community servers again. To only update what is displayed, use {@link #rebuildCommunity()}. */
    public void refreshCommunity(){
        communityRefreshes++;
        communityHosts.clear();
        communityResults.clear();
        pingedGroups.clear();
        communityGroups.clear();

        if(!fetchedServers){
            fetchServers();
        }

        //if the servers have been fetched, use the fetched list
        //otherwise use the cached list + the extra servers that may have been included by mods
        var servers = fetchedServers ? defaultServers : tmpServers.clear().addAll(cachedServers).addAll(defaultServers);
        for(int i = 0; i < servers.size; i ++){
            communityGroups.add(servers.get((i + servers.size/2) % servers.size));
        }

        pingCommunity();
        rebuildCommunity();
    }

    /** Pings the displayed groups that haven't been pinged since the last refresh. */
    void pingCommunity(){
        int cur = communityRefreshes;

        for(ServerGroup group : communityGroups){
            if((group.hidden() && !showHidden) || !pingedGroups.add(group)) continue;

            for(String address : group.addresses){
                String resaddress = address.contains(":") ? address.split(":")[0] : address;
                int resport = address.contains(":") ? Strings.parseInt(address.split(":")[1]) : port;

                net.pingHost(resaddress, resport, res -> {
                    if(communityRefreshes != cur) return;
                    res.port = resport;
                    res.group = group.name;

                    communityHosts.add(res);
                    communityResults.add(new CommunityResult(group, res));

                    //don't recache the texture for a while
                    if(fontIgnoreDirtyTask == null){
                        FreeTypeFontData.ignoreDirty = true;
                        fontIgnoreDirtyTask = Time.runTask(0.6f * 60f, () -> {
                            FreeTypeFontData.ignoreDirty = false;
                            fontIgnoreDirtyTask = null;
                        });
                    }

                    if(showResult(group, res)) sortCommunity();
                }, e -> {});
            }
        }
    }

    /** Displays the known community servers using the current search, sorting and size, without pinging anything. */
    void rebuildCommunity(){
        global.clear();
        global.background(null);
        groupTables.clear();
        noResults = null;

        if(fetchingCommunityServersErrored){ // FINISHME: Bundle
            global.add("Error: Unable to fetch community servers list.").color(Color.red).center();
            global.row();
        }

        for(ServerGroup group : communityGroups){
            boolean hidden = group.hidden();
            if(hidden && !showHidden) continue;

            Table[] groupTable = {null, null};
            groupTables.put(group, groupTable);

            boolean favorite = group.favorite();
            if(group.prioritized || favorite){
                //reserve a place at the top; the header of non-favorites only appears once a server is found
                addHeader(groupTable, group, hidden, favorite, favorite && !group.prioritized);
            }
        }

        boolean any = false;
        for(var result : communityResults){
            any |= showResult(result.group, result.host);
        }
        if(any){
            sortCommunity();
        }else if(communityResults.any() && !serverSearch.isEmpty()){
            noResults = global.add("@none.found").pad(10f).get();
            global.row();
        }
    }

    boolean matchesSearch(ServerGroup group, Host res){
        return serverSearch.isEmpty() || group.name.toLowerCase().contains(serverSearch)
            || Strings.stripColors(res.name.toLowerCase()).contains(serverSearch)
            || Strings.stripColors(res.description.toLowerCase()).contains(serverSearch)
            || Strings.stripColors(res.mapname.toLowerCase()).contains(serverSearch)
            || (res.modeName != null && Strings.stripColors(res.modeName.toLowerCase()).contains(serverSearch));
    }

    /** @return whether the host was added to the list */
    boolean showResult(ServerGroup group, Host res){
        Table[] groupTable = groupTables.get(group);
        boolean hidden = group.hidden();
        if(groupTable == null || (hidden && !showHidden) || !matchesSearch(group, res)) return false;

        if(noResults != null){
            noResults.remove();
            noResults = null;
        }

        if(groupTable[1] == null){
            addHeader(groupTable, group, hidden, group.favorite(), true);
        }

        //hub servers are ignored
        if(!Strings.stripColors(res.name).toLowerCase(Locale.ROOT).contains("hub") && groupTable[0].userObject instanceof Integer count){
            //hack: apply large numerical offset to favorite servers
            groupTable[0].userObject = Math.max(count, count >= favoriteCountOffset ? res.players + favoriteCountOffset : res.players);
        }

        addCommunityHost(res, groupTable[1]);

        groupTable[0].margin(5f);
        groupTable[0].pack();
        return true;
    }

    /** Sorts groups by player count, descending. Does nothing when sorting by ping, as servers are already added in that order. */
    void sortCommunity(){
        if(sortPing) return;

        Seq<Element> children = new Seq<>(global.getChildren());
        Seq<Element> sorted = children.copy().sort(c -> c instanceof Table t && t.userObject instanceof Integer playerCount ? -playerCount : 0);
        if(sorted.equals(children)) return;

        global.clearChildren();
        for(var child : sorted){
            global.add(child).fillX().left().row();
        }
    }

    void addHeader(Table[] groupTable, ServerGroup group, boolean hidden, boolean favorite, boolean doInit){ // outlined separately
        if(groupTable[0] == null){
            global.table(t -> groupTable[0] = t).with(t -> t.userObject = favorite ? favoriteCountOffset : 0).fillX().left().row();
        }
        groupTable[0].visible(() -> doInit);
        if(!doInit){
            return;
        }

        groupTable[0].table(head -> {
            Color col = group.prioritized ? Pal.accent : Color.lightGray;
            if(!group.name.isEmpty()){
                head.add(group.name).color(col).padRight(4);
            }
            head.image().height(ClientTheme.enabled() ? 2f : 3f).growX().color(ClientTheme.enabled() ? ClientTheme.hover : col);

            //button for showing/hiding servers
            ImageButton[] image = {null, null};
            image[0] = head.button(Icon.star, new ImageButton.ImageButtonStyle(){{
                imageUpColor = favorite ? Pal.accent : Color.lightGray;
                imageDownColor = Color.white;
            }}, () -> {
                group.setFavorite(!group.favorite());
                image[0].getStyle().imageUpColor = group.favorite() ? Pal.accent : Pal.lightishGray;
            }).size(40f).get();
            image[0].getStyle().imageUpColor = favorite ? Pal.accent : Pal.lightishGray;

            //button for showing/hiding servers
            image[1] = head.button(hidden ? Icon.eyeOffSmall : Icon.eyeSmall, Styles.grayi, () -> {
               group.setHidden(!group.hidden());
               image[1].getStyle().imageUp = group.hidden() ? Icon.eyeOffSmall : Icon.eyeSmall;
               if(group.hidden() && !showHidden){
                   groupTable[0].remove();
               }
            }).size(40f).get();
            image[1].addListener(new Tooltip(t -> t.background(Styles.black6).margin(4).label(() -> !group.hidden() ? "@server.shown" : "@server.hidden")));
        }).width(targetWidth() * columns()).padBottom(-2).row();

        groupTable[1] = groupTable[0].row().table().top().left().grow().get();
    }

    int columns(){
        return Mathf.clamp((int)(availableWidth() / minCardWidth), 1, 4);
    }

    float availableWidth(){
        return Core.graphics.getWidth() / Scl.scl() * 0.9f;
    }

    /** Whether the bottom buttons don't fit in a single row. */
    boolean narrow(){
        return availableWidth() < 800f;
    }

    void addCommunityHost(Host host, Table container){
        global.background(null);
        String versionString = getVersionString(host);
        float w = targetWidth();

        container.left().top();

        Button[] button = {null};

        button[0] = container.button(b -> {}, style, () -> {
            if(button[0].childrenPressed()) return;

            Events.fire(new ClientPreConnectEvent(host));
            if(!Core.settings.getBool("server-disclaimer", false)){
                ui.showCustomConfirm("@warning", "@servers.disclaimer", "@ok", "@back", () -> {
                    Core.settings.put("server-disclaimer", true);
                    safeConnect(host.address, host.port, host.version);
                }, () -> {
                    Core.settings.put("server-disclaimer", false);
                });
            }else{
                safeConnect(host.address, host.port, host.version);
            }
        }).width(w).padBottom(7).padRight(4f).top().left().growY().uniformY().get();
        button[0].clicked(l -> l.setButton(KeyCode.mouseRight), () -> Core.app.setClipboardText(host.address)); // FINISHME: (Mar 2024) does this still work with the new changes here?


        Table inner = new Table(Tex.whiteui);
        inner.setColor(ClientTheme.card()); // Client related

        button[0].clearChildren();
        button[0].add(inner).height(45f).growX();

        inner.add(host.name + "   " + versionString).left().padLeft(10f).wrap().style(Styles.outlineLabel).growX();

        inner.button(Icon.add, Styles.emptyi, () -> {
            Server server = new Server();
            server.setIP(host.address + ":" + host.port);
            servers.add(server);
            saveServers();
            setupRemote();
            refreshServer(server);
        }).margin(3f).pad(8f).padRight(4f).top().right();

        button[0].row();

        buildServer(host, button[0].table(t -> {}).grow().get(), false, false);

        if((container.getChildren().size) % columns() == 0){
            container.row();
        }
    }

    void finishLocalHosts(){
        Table t = new Table(Tex.button);
        Table ta = new Table();
        if(steam){
            ta.check(" " + Core.bundle.get("client.globalsearch"), Core.settings.getBool("steamGlobal"), b -> Core.settings.put("steamGlobal", b));
            ta.row();
            Core.settings.remove("propagateBans");
            if(Core.settings.getBool("steamadmintools")) {
                ta.check(" [lightgray]Propagate ban list", b -> { Core.settings.put("propagateBans", b); Http.get(steamBansURLs[1].replace("cdn.", "purge.")).block(r -> Log.info(r.getStatus().code + "\n" + r.getResultAsString())); refreshLocal(); }).left();
                ta.row();
            }
        }

        if(totalHosts == 0){
            local.clear();
            ta.add("@hosts.none").pad(10f);
        }
        if(ta.hasChildren()){
            t.add(ta);
            t.add().growX();
            t.button(Icon.refresh, this::refreshLocal).pad(-12f).padLeft(0).width(70f).fillY();
            local.row();
            local.add(t).colspan(columns()).fillX();
        }
        local.background(null);
    }

    void addLocalHost(Host host){
        if(totalHosts == 0){
            local.clear();
        }
        local.background(null);
        totalHosts++;
        float w = targetWidth();

        if((local.getChildren().size) % columns() == 0){
            local.row();
        }

        local.button(b -> buildServer(host, b, true, true), style, () -> {
            Events.fire(new ClientPreConnectEvent(host));
            safeConnect(host.address, host.port, host.version);
        }).width(w).top().left().pad(2f).growY();
    }

    public void connect(String ip, int port){
        if(player.name.trim().isEmpty()){
            ui.showInfo("@noname");
            return;
        }

        ui.loadfrag.show("@connecting");

        ui.loadfrag.setButton(() -> {
            ui.loadfrag.hide();
            netClient.disconnectQuietly();
        });

        if (ip.startsWith("steam:")) doConnect(null, ip, port);
        else net.pingHost(ip, port, h -> doConnect(h, ip, port), e -> { // Make a second attempt on timeout
            if (e instanceof SocketTimeoutException) net.pingHost(ip, port, h -> doConnect(h, ip, port), ex -> net.showError(ex));
            else net.showError(e);
        });
    }

    /* Connection is wrapped in a ping so that host is guaranteed to not be null when joining a server (unless it's a steam server FINISHME: Add a default host?) */
    private void doConnect(Host host, String ip, int port) {
        if (Core.settings.getBool("allowjoinany") && host != null && host.version != -1) ClientVars.spoofedBuild = host.version;
        ui.editor.hide();
        logic.reset();
        net.reset();
        Vars.netClient.beginConnecting();
        net.connect(lastIp = ip, lastPort = port, () -> {
            if(net.client()){
                hide();
                add.hide();
                lastHost = host;
            }
        });
    }

    public void reconnect(){
        if(lastIp == null || lastIp.isEmpty()) return;
        ui.loadfrag.show("@reconnecting");

        ping = Timer.schedule(() -> {
            net.pingHost(lastIp, lastPort, host -> {
                if(ping == null) return;
                ping.cancel();
                ping = null;
                connect(lastIp, lastPort);
            }, exception -> {});
        }, 1, 1);

        ui.loadfrag.setButton(() -> {
            ui.loadfrag.hide();
            if(ping == null) return;
            ping.cancel();
            ping = null;
        });
    }

    void safeConnect(String ip, int port, int version){
        if(!Core.settings.getBool("allowjoinany") && version != Version.build && Version.build != -1 && version != -1){
            ui.showInfo("[scarlet]" + (version > Version.build ? KickReason.clientOutdated : KickReason.serverOutdated) + "\n[]" +
                Core.bundle.format("server.versions", Version.build, version));
        }else{
            connect(ip, port);
        }
    }

    float targetWidth(){
        return Math.min(availableWidth() / columns() - 5f, maxCardWidth);
    }

    @SuppressWarnings("unchecked")
    private void loadServers(){
        sortPing = Core.settings.getBool("sort-servers-ping", true);
        servers = Core.settings.getJson("servers", Seq.class, Server.class, Seq::new);

        //load imported legacy data
        if(Core.settings.has("server-list")){
            servers = LegacyIO.readServers();
            Core.settings.remove("server-list");
        }

        fetchServers();
    }

    public static void fetchServers(){
        var urls = beList ? serverJsonBeURLs : serverJsonURLs;

        if(Core.settings.getBool("communityservers", true)){
            try{
                if(!loadedServerCache && serverCacheFile.exists()){
                    loadedServerCache = true;
                    cachedServers.addAll(parseServerString(serverCacheFile.readString()));
                }
            }catch(Exception e){
                Log.err("Failed to load cached server file", e);
            }

            fetchServers(urls, 0, false);
        }
    }

    private static void fetchServers(String[] urls, int index, boolean refreshCommunity){
        if(index >= urls.length) return;
        Log.debug("Fetching community servers at @", urls[index]);

        Http.get(urls[index])
        .error(t -> {
            if(fetchedServers) return;

            if(index < urls.length - 1){
                Log.debug("Failed to fetch community servers from @, trying next url.", urls[index]);
                //attempt fetching from the next URL upon failure
                Timer.schedule(() -> fetchServers(urls, index + 1, refreshCommunity), 0.5f);
            }else{
                Log.err("Failed to fetch community servers", t);
                fetchingCommunityServersErrored = true;
                Core.app.post(ui.join::refreshCommunity); // Refresh community list to show error (terrible)
            }
        })
        .submit(result -> {
            if(fetchedServers) return;

            String text = result.getResultAsString();
            Seq<ServerGroup> servers = parseServerString(text);
            //modify default servers on main thread
            Core.app.post(() -> {
                if(fetchedServers) return;
                fetchingCommunityServersErrored = false;
                //cache the server list to a file, so it can be loaded in case of an outage later
                try{
                    serverCacheFile.writeString(text);
                }catch(Exception e){
                    Log.err("Failed to write server cache", e);
                }
                defaultServers.addAll(servers);
                fetchedServers = true;
                if(refreshCommunity) ui.join.refreshCommunity(); // terrible.
                Log.info("Fetched @ community servers.", defaultServers.sum(s -> s.addresses.length));
                if(onCommunityFetch != null){
                    onCommunityFetch.run();
                    onCommunityFetch = null;
                }
            });
        });
    }

    private static Seq<ServerGroup> parseServerString(String str){
        Jval val = Jval.read(str);
        Seq<ServerGroup> servers = new Seq<>();
        val.asArray().each(child -> {
            String name = child.getString("name", "");
            boolean prioritized = child.getBool("prioritized", false);
            String[] addresses;
            if(child.has("addresses") || (child.has("address") && child.get("address").isArray())){
                addresses = (child.has("addresses") ? child.get("addresses") : child.get("address")).asArray().map(Jval::asString).toArray(String.class);
            }else{
                addresses = new String[]{child.getString("address", "<invalid>")};
            }
            servers.add(new ServerGroup(name, addresses, prioritized));
        });
        servers.shuffle();
        return servers;
    }

    private void saveServers(){
        Core.settings.putJson("servers", Server.class, servers);
    }

    private String getVersionString(Host host){
        if(host.version == -1){
            return Core.bundle.format("server.version", Core.bundle.get("server.custombuild"), "");
        }else if(host.version == 0){
            return Core.bundle.get("server.outdated");
        }else if(host.version < Version.build && Version.build != -1){
            return "\n" + Core.bundle.format("server.version", host.version, host.versionType) + " " + Core.bundle.get("server.outdated");
        }else if(host.version > Version.build && Version.build != -1){
            return "\n" + Core.bundle.format("server.version", host.version, host.versionType) + " " + Core.bundle.get("server.outdated.client");
        }else if(host.version == Version.build && Version.type.equals(host.versionType)){
            //not important
            return "";
        }else{
            return Core.bundle.format("server.version", host.version, "official".equals(host.versionType) ? "" : host.versionType);
        }
    }

    record CommunityResult(ServerGroup group, Host host){}

    public static class Server{
        public String ip;
        public int port;

        transient Table content;
        transient public Host lastHost;
        transient boolean pinging;
        transient int pingId;

        void setIP(String ip){
            lastHost = null; //info of the previous address is no longer valid
            try{
                boolean isIpv6 = Strings.count(ip, ':') > 1;
                if(isIpv6 && ip.lastIndexOf("]:") != -1 && ip.lastIndexOf("]:") != ip.length() - 1){
                    int idx = ip.indexOf("]:");
                    this.ip = ip.substring(1, idx);
                    this.port = Integer.parseInt(ip.substring(idx + 2));
                }else if(!isIpv6 && ip.lastIndexOf(':') != -1 && ip.lastIndexOf(':') != ip.length() - 1){
                    int idx = ip.lastIndexOf(':');
                    this.ip = ip.substring(0, idx);
                    this.port = Integer.parseInt(ip.substring(idx + 1));
                }else{
                    this.ip = ip;
                    this.port = Vars.port;
                }
            }catch(Exception e){
                this.ip = ip;
                this.port = Vars.port;
            }
        }

        String displayIP(){
            if(Strings.count(ip, ':') > 1){
                return port != Vars.port ? "[" + ip + "]:" + port : ip;
            }else{
                return ip + (port != Vars.port ? ":" + port : "");
            }
        }

        public Server(){
        }
    }
}
