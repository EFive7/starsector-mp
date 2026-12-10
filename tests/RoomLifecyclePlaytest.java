import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import ssmp.client.MpClientConfig;
import ssmp.client.MpClientNetwork;
import ssmp.client.ServerConnectOverlay;
import ssmp.protocol.FleetRoster;
import ssmp.protocol.NetProtocol;
import ssmp.protocol.PlayerInputFrame;
import ssmp.protocol.RoomState;
import ssmp.protocol.TacticalState;
import ssmp.protocol.WorldSnapshot;
import ssmp.server.ServerConfig;

public final class RoomLifecyclePlaytest {
    private static int failed;
    private static int port;
    private static final List<MpClientNetwork> clients = new ArrayList<>();
    private static final String[] FLEET = {"shrike_Attack", "hammerhead_Balanced", "wolf_Assault"};
    private static final String[] ALTERNATE = {"ox_Standard", "ox_Standard", "ox_Standard"};

    private static void record(String id, boolean ok, Object detail) {
        System.out.println("RESULT\t" + id + "\t" + (ok ? "PASS" : "FAIL") + "\t" + detail);
        if (!ok) failed++;
    }

    private static void await(String stage, BooleanSupplier condition) throws InterruptedException {
        long until = System.nanoTime() + 15_000_000_000L;
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() >= until) throw new AssertionError("Stage timed out: " + stage);
            Thread.sleep(10);
        }
    }

    private static RoomState room(MpClientNetwork net) { return net.getRoom(); }
    private static int id(MpClientNetwork net) { return net.getJoinAck().playerId; }

    private static MpClientNetwork join(String name, int endpoint) throws Exception {
        MpClientConfig config = new MpClientConfig();
        config.playerName = name;
        config.serverHost = "127.0.0.1";
        config.serverPort = endpoint;
        MpClientNetwork client = new MpClientNetwork(config);
        clients.add(client);
        client.start();
        await("join " + name, () -> client.getJoinAck() != null && room(client) != null);
        return client;
    }

    private static void action(MpClientNetwork c, byte command) {
        c.sendRoomAction(room(c).epoch, command, null);
    }

    private static void confirm(MpClientNetwork c, String[] fleet) {
        c.sendRoomAction(room(c).epoch, RoomState.CONFIRM, fleet);
    }

    private static void team(MpClientNetwork c, byte choice, MpClientNetwork observer) throws Exception {
        action(c, choice);
        int team = choice == RoomState.JOIN_A ? 0 : 1;
        await("team choice", () -> room(observer).member(id(c)) != null && room(observer).member(id(c)).team == team);
    }

    private static void clearClients() throws Exception {
        for (MpClientNetwork client : clients) client.stop();
        clients.clear();
        Thread.sleep(250);
    }

    private static final class Link implements AutoCloseable {
        final ServerSocket listener;
        private Socket current;
        private boolean paused;

        Link() throws IOException {
            listener = new ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"));
            Thread acceptor = new Thread(this::accept, "room-test-relay");
            acceptor.setDaemon(true);
            acceptor.start();
        }

        private void accept() {
            while (!listener.isClosed()) {
                try {
                    Socket client = listener.accept();
                    synchronized (this) {
                        while (paused && !listener.isClosed()) wait();
                        if (listener.isClosed()) { client.close(); return; }
                        current = new Socket("127.0.0.1", port);
                        pipe(client, current);
                        pipe(current, client);
                    }
                } catch (IOException | InterruptedException end) { return; }
            }
        }

        private void pipe(Socket from, Socket to) {
            Thread relay = new Thread(() -> {
                try (from; to) { from.getInputStream().transferTo(to.getOutputStream()); }
                catch (IOException closed) {}
            }, "room-test-stream");
            relay.setDaemon(true);
            relay.start();
        }

        synchronized void cut() throws IOException { paused = true; current.close(); }
        synchronized void restore() { paused = false; notifyAll(); }
        public synchronized void close() throws IOException {
            listener.close();
            if (current != null) current.close();
            restore();
        }
    }

    private static void lobby() throws Exception {
        var a = join("Twin", port);
        var b = join("Twin", port);
        await("two players", () -> room(a).members.size() == 2);
        record("L01", id(a) != id(b) && room(a).member(id(b)).name.equals("Twin"), id(a) + "," + id(b));
        record("L02", room(a).hostId == id(a) && room(a).member(id(a)).team == -1
                && a.getJoinAck().roster.ships.isEmpty(), "host=" + room(a).hostId + " team=" + room(a).member(id(a)).team);
        team(a, RoomState.JOIN_A, b);
        team(b, RoomState.JOIN_A, a);
        action(a, RoomState.START);
        Thread.sleep(250);
        record("L03", room(b).phase == RoomState.WAITING && !room(b).bothTeamsPresent(), "phase=" + room(b).phase);
        team(b, RoomState.JOIN_B, a);
        record("L04", room(a).bothTeamsPresent() && room(a).members.size() == 2, "teams=0," + room(a).member(id(b)).team);
        action(a, RoomState.START);
        action(a, RoomState.START);
        await("selection", () -> room(a).phase == RoomState.SELECTING && room(b).phase == RoomState.SELECTING);
        int oldEpoch = room(a).epoch;
        confirm(a, FLEET);
        await("first ready", () -> room(b).member(id(a)).ready);
        record("L05", room(a).phase == RoomState.SELECTING && !room(b).member(id(b)).ready,
                "issued START twice, first confirmation epoch=" + oldEpoch);
        b.stop();
        await("cancel", () -> room(a).phase == RoomState.WAITING);
        record("L06", room(a).epoch > oldEpoch && !room(a).member(id(a)).ready
                && a.getJoinAck().controlledShipId < 0, "epochs=" + oldEpoch + "," + room(a).epoch);
        var replacement = join("Replacement", port);
        team(replacement, RoomState.JOIN_B, a);
        action(a, RoomState.START);
        await("replacement selection", () -> room(a).phase == RoomState.SELECTING);
        a.sendRoomAction(oldEpoch, RoomState.CONFIRM, FLEET);
        Thread.sleep(200);
        record("L07", !room(a).member(id(a)).ready, "old confirmation in new selection, ready=" + room(a).member(id(a)).ready);
        clearClients();
    }

    private static void order() throws Exception {
        try (Link link = new Link()) {
            var host = join("Host", port);
            var returning = join("Early", link.listener.getLocalPort());
            var continuous = join("Continuous", port);
            team(returning, RoomState.JOIN_A, host);
            int before = id(returning);
            link.cut();
            await("seat offline", () -> room(host).members.size() == 2);
            link.restore();
            await("seat online", () -> room(host).members.size() == 3 && returning.getJoinAck() != null && room(returning) != null);
            record("L08", id(returning) == before && room(host).member(before).team == 0,
                    "returning id=" + before + "/" + id(returning));
            record("L09", room(host).hostId == id(host), "host still=" + room(host).hostId);
            host.stop();
            await("host migration", () -> room(continuous).members.size() == 2);
            record("L10", room(continuous).hostId == id(continuous),
                    "oldest continuously connected=" + id(continuous) + " actual=" + room(continuous).hostId);
            clearClients();
        }
    }

    private static void switchSlot(MpClientNetwork c, int slot, int seq) {
        var input = new PlayerInputFrame();
        input.seq = seq;
        input.clientShipId = c.getLatestSnapshot().controlledShipId;
        input.battleEpoch = room(c).epoch;
        input.requestedShipSlot = (byte) slot;
        c.sendInput(input);
    }

    private static void battle() throws Exception {
        try (Link observerLink = new Link(); Link pilotLink = new Link()) {
            var a = join("Alpha", port);
            var b = join("Bravo", pilotLink.listener.getLocalPort());
            var last = join("Unready", port);
            team(a, RoomState.JOIN_A, b);
            team(b, RoomState.JOIN_B, a);
            team(last, RoomState.JOIN_B, a);
            action(a, RoomState.START);
            await("battle selection", () -> room(b).phase == RoomState.SELECTING);
            var o = join("Observer", observerLink.listener.getLocalPort());
            record("L11", room(o).phase == RoomState.SELECTING && room(o).member(id(o)).team < 0,
                    "late join team=" + room(o).member(id(o)).team);
            confirm(a, FLEET);
            confirm(a, ALTERNATE);
            confirm(b, FLEET);
            await("two ready", () -> room(o).member(id(a)).ready && room(o).member(id(b)).ready);
            record("L12", room(o).phase == RoomState.SELECTING && !room(o).member(id(last)).ready,
                    "phase before unready player exits=" + room(o).phase);
            last.stop();
            for (var c : List.of(a,b,o)) {
                await("three see fight", () -> c.getLatestSnapshot() != null
                        && c.getLatestSnapshot().battleState == WorldSnapshot.STATE_FIGHTING && room(c).phase == RoomState.IN_BATTLE);
            }
            var roster = a.getJoinAck().roster;
            record("L13", roster.ships.size() == 6 && room(o).members.size() == 3, "deployed=" + roster.ships.size());
            boolean first = true;
            for (int i=0; i<FLEET.length; i++) first &= FLEET[i].equals(roster.ownedSlot(id(a),i).variantId);
            record("L14", first, "initial loadout slot 0=" + roster.ownedSlot(id(a),0).variantId);
            record("L15", o.getLatestSnapshot().controlledShipId == -1 && o.getLatestSnapshot().ships.size() == 6,
                    "observer control=" + o.getLatestSnapshot().controlledShipId);
            int observerId = id(o);
            observerLink.cut();
            await("spectator left", () -> room(a).members.size() == 2);
            observerLink.restore();
            await("spectator rejoined", () -> room(a).members.size() == 3 && o.getJoinAck() != null && room(o) != null);
            record("L16", id(o) == observerId && o.getJoinAck().teamId < 0, "observer id=" + observerId + "/" + id(o));
            int yourA = roster.ownedSlot(id(a),1).shipId, yourB = roster.ownedSlot(id(b),2).shipId;
            switchSlot(a,1,1);
            switchSlot(b,2,1);
            await("parallel switches", () -> a.getLatestSnapshot().controlledShipId==yourA && b.getLatestSnapshot().controlledShipId==yourB);
            record("L17", yourA!=yourB, "controls=" + yourA + "," + yourB);
            switchSlot(b,2,2);
            Thread.sleep(250);
            record("L18", b.getLatestSnapshot().controlledShipId==yourB, "repeat F3, ship=" + yourB);
            int battleEpoch=room(a).epoch, before=id(b);
            pilotLink.cut();
            await("pilot offline", () -> room(a).members.size()==2);
            pilotLink.restore();
            await("pilot recovery", () -> b.getJoinAck()!=null && room(a).members.size()==3
                    && b.getLatestSnapshot()!=null && b.getLatestSnapshot().battleEpoch==battleEpoch);
            record("L19", id(b)==before && b.getLatestSnapshot().controlledShipId==yourB,
                    "before/after ship=" + yourB + "/" + b.getLatestSnapshot().controlledShipId);
            var tactic=new TacticalState();
            tactic.fullAssault=true;
            action(o, RoomState.SURRENDER);
            b.sendRoomAction(battleEpoch - 1, RoomState.SURRENDER, null);
            b.sendTacticalSync(battleEpoch,tactic);
            await("B tactical", () -> b.getLatestSnapshot().teamTactical.fullAssault);
            record("L20", !a.getLatestSnapshot().teamTactical.fullAssault && !o.getLatestSnapshot().teamTactical.fullAssault,
                    "full assault visible to B=" + b.getLatestSnapshot().teamTactical.fullAssault);
            a.stop();
            await("fighting host leaves", () -> room(o).members.size()==2);
            record("L21", room(o).phase==RoomState.IN_BATTLE && room(o).epoch==battleEpoch, "battle epoch=" + room(o).epoch);
            record("S01", b.getLatestSnapshot().battleState == WorldSnapshot.STATE_FIGHTING,
                    "spectator and prior round cannot surrender this battle");
            action(b, RoomState.SURRENDER);
            action(b, RoomState.SURRENDER);
            for (var client : List.of(b, o)) {
                await("B surrender gives A the win", () -> client.getLatestSnapshot().battleState == WorldSnapshot.STATE_TEAM_A_WIN);
            }
            record("S02", b.getLatestSnapshot().ships.stream().anyMatch(ship -> ship.teamId == 0
                    && (ship.flags & WorldSnapshot.SHIP_ALIVE) != 0), "B lost with a surviving ship");
            var newHost=room(o).hostId==id(o)?o:b;
            newHost.sendResetRequest();
            await("both return", () -> room(b).phase==RoomState.WAITING && room(o).phase==RoomState.WAITING);
            record("L22", room(o).members.size()==2 && !room(b).member(id(b)).ready
                    && b.getJoinAck().roster.ships.isEmpty(), "waiting members=" + room(o).members.size());
            clearClients();
            var clean=join("Fresh",port);
            record("L23", room(clean).members.size()==1 && !room(clean).bothTeamsPresent() && room(clean).hostId==id(clean),
                    "new host=" + room(clean).hostId);
            clearClients();
        }
    }

    private static void config(Path data) throws Exception {
        Path cfg=Files.createTempFile(data,"server-config-", ".properties");
        try {
            Files.writeString(cfg,"max-players=typo\ntick-rate=37\nsnapshot-rate=13\nallow-ai-control-unpiloted=false\n");
            var c=ServerConfig.loadOrCreate(cfg.toFile());
            record("C01", c.maxPlayers==8 && c.tickRate==37 && c.snapshotRate==13 && !c.allowAiControlUnpiloted,
                    "slots/tick/snap/ai=" + c.maxPlayers+"/"+c.tickRate+"/"+c.snapshotRate+"/"+c.allowAiControlUnpiloted);
            Files.writeString(cfg,"auto-reset-seconds=NaN\n");
            c=ServerConfig.loadOrCreate(cfg.toFile());
            record("C02", c.autoResetSeconds==8f, "reset seconds="+c.autoResetSeconds);
            Files.writeString(cfg,"allow-ai-control-unpiloted=treu\n");
            c=ServerConfig.loadOrCreate(cfg.toFile());
            record("C03", c.allowAiControlUnpiloted, "AI="+c.allowAiControlUnpiloted);
            Files.writeString(cfg,"server-port=70000\n");
            c=ServerConfig.loadOrCreate(cfg.toFile());
            record("C04", c.port==FleetRoster.DEFAULT_PORT, "port="+c.port);
            Files.writeString(cfg,"auto-reset-seconds=0\nmax-players=900\ntick-rate=1\nsnapshot-rate=12\n");
            c=ServerConfig.loadOrCreate(cfg.toFile());
            record("C05", c.autoResetSeconds==0f && c.maxPlayers==127 && c.tickRate==20 && c.snapshotRate==12,
                    "explicit reset/slots/tick/snap="+c.autoResetSeconds+"/"+c.maxPlayers+"/"+c.tickRate+"/"+c.snapshotRate);
        } finally { Files.deleteIfExists(cfg); }
    }

    private static String submit(String address,String typed,int port,String name) throws Exception {
        var config=new MpClientConfig();
        config.serverHost=address;config.serverPort=port;config.playerName=name;
        var panel=new ServerConnectOverlay(config);
        if(typed!=null) {
            Field field=panel.getClass().getDeclaredField("hostText");field.setAccessible(true);field.set(panel,"");
            field=panel.getClass().getDeclaredField("activeField");field.setAccessible(true);field.setInt(panel,1);
            Method append=panel.getClass().getDeclaredMethod("appendCharToActiveField",char.class);append.setAccessible(true);
            for(char c:typed.toCharArray())append.invoke(panel,c);
        }
        final String[] result={"rejected"};
        Method method=panel.getClass().getDeclaredMethod("tryConnect",ServerConnectOverlay.ConnectCallback.class);
        method.setAccessible(true);
        method.invoke(panel,new ServerConnectOverlay.ConnectCallback(){
            public void onConnect(String n,String h,int p){result[0]=n+"|"+h+"|"+p;}
            public void onDisconnect(){}
        });
        return result[0];
    }

    private static void endpoint(String id,String initial,String typed,int port,String name,String expected)throws Exception {
        String got=submit(initial,typed,port,name);
        record(id,got.equals(expected),"expected="+expected+" actual="+got);
    }

    private static void text()throws Exception {
        endpoint("N01","localhost:30123",null,25565,"QA","QA|localhost|30123");
        endpoint("N02","2001:db8::17",null,25565,"QA","QA|2001:db8::17|25565");
        endpoint("N03","127.0.0.1","[::1]:32765",25565,"QA","QA|::1|32765");
        endpoint("N04","127.0.0.1","room.test:12x34",25565,"QA","rejected");
        endpoint("N05","localhost",null,65536,"QA","rejected");
        endpoint("N06","localhost",null,25565,"   ","Pilot|localhost|25565");
        String dns="fleet-alpha.multiplayer-matches.region-one.example.test";
        endpoint("N07","127.0.0.1",dns,25565,"QA","QA|"+dns+"|25565");
        endpoint("N09","[2001:db8::17]:30303",null,25565,"QA","QA|2001:db8::17|30303");
        String prefix="舰".repeat(39)+"ab";
        ByteBuffer bytes=ByteBuffer.allocate(256);
        NetProtocol.writeString(bytes,prefix+"测");
        String got=NetProtocol.readString(bytes.flip());
        record("N08",got.equals(prefix),"decoded length="+got.length()+" trailing codepoint="+Integer.toHexString(got.codePointBefore(got.length())));
    }

    public static void main(String[] args)throws Exception {
        port=Integer.parseInt(args[0]);
        try {
            config(Path.of(args[1]));
            text();
            lobby();
            order();
            battle();
            System.out.println("COMPLETED failed="+failed);
        }finally{clearClients();}
        if(failed!=0)System.exit(1);
    }
}
