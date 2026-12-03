package mindustry.client.scheme;

import arc.*;
import arc.util.*;
import mindustry.client.scheme.tools.*;
import mindustry.game.EventType.*;
import mindustry.gen.*;

import static mindustry.Vars.*;

/**
 * Scheme Size server handshake. A server running Scheme Size answers the "schemesize.available" packet,
 * optionally with a bitmask of {@link DisabledTools} that the server forbids.
 * (The mod's player-subtitle exchange is not ported.)
 */
public class ServerIntegration {

    /** Whether the server answered the handshake. */
    public static boolean schemeAvailable;

    public static void load(){
        // Server side: echo the handshake so other scheme users can detect a client-hosted game
        netServer.addBinaryPacketHandler("schemesize.available", (player, data) -> {
            try{
                if(data == null || data.length > 64) return;
                Call.clientBinaryPacketReliable(player.con, "schemesize.available", data);
            }catch(Exception e){
                Log.warn("Invalid schemesize.available packet from @", player.name, e);
            }
        });

        Events.run(HostEvent.class, ServerIntegration::clear);
        Events.run(ClientPreConnectEvent.class, ServerIntegration::clear);

        netClient.addBinaryPacketHandler("schemesize.available", data -> {
            try{
                if(data == null || data.length == 0) return;
                schemeAvailable = true;
                DisabledTools.clear();
                DisabledTools.set(data);
            }catch(Exception e){
                Log.warn("Invalid schemesize.available packet", e);
            }
        });

        Events.on(WorldLoadEndEvent.class, e -> {
            if(!net.client()){
                DisabledTools.clear();
                return;
            }

            Runnable[] task = new Runnable[1];
            task[0] = () -> {
                if(!state.isGame()){
                    Time.runTask(60f, task[0]);
                    return;
                }
                Core.app.post(() -> Call.serverBinaryPacketReliable("schemesize.available", new byte[]{0}));
            };
            task[0].run();
        });
    }

    public static void clear(){
        schemeAvailable = false;
        DisabledTools.clear();
    }
}
