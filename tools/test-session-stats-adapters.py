#!/usr/bin/env python3
"""Exercise the real Session Stats adapter (ornithe SessionStatsWatch) without starting Minecraft.

Only platform services are stubbed; the watcher, its chat event, the tally and the parsers
are production sources. Requires Python 3 and a JDK (JAVA_HOME, or javac/java on PATH). Each case
runs in a fresh JVM so static session state cannot leak between cases.
"""
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[1]

STUBS = {
    'com/bedwarsqol/config/ClientSettings.java': '''package com.bedwarsqol.config;
public class ClientSettings { public boolean sessionStatsEnabled,sessionStatsHoldKey; public int sessionStatsKeyCode; }''',
    'com/bedwarsqol/stats/GameSessionTracker.java': '''package com.bedwarsqol.stats;
public class GameSessionTracker { public static int currentSessionId(){return 1;} }''',
    'com/bedwarsqol/stats/HypixelContext.java': '''package com.bedwarsqol.stats;
import net.minecraft.client.Minecraft;
public class HypixelContext {
 public static boolean hypixel=true, active=true;
 public static boolean isOnHypixel(){return hypixel;}
 public static boolean isInBedwars(){return Minecraft.getMinecraft().theWorld!=null;}
 public static boolean isInActiveBedwarsGame(){return active && isInBedwars();}
 public static boolean isInBedwarsQueue(){return !active && isInBedwars();}
}''',
    'com/bedwarsqol/feature/DiagLog.java': '''package com.bedwarsqol.feature;
public class DiagLog {
 public static final java.util.List<String> lines=new java.util.ArrayList<String>();
 public static void log(String s){lines.add(s);}
}''',
    'com/bedwarsqol/feature/TeamColors.java': '''package com.bedwarsqol.feature;
public class TeamColors {public static char code(String s){return 'c';} }''',
    'com/bedwarsqol/feature/ModChat.java': '''package com.bedwarsqol.feature;
import net.minecraft.util.IChatComponent;
public class ModChat {public static boolean isMarked(IChatComponent c){return false;} }''',
    'net/minecraft/util/IChatComponent.java': '''package net.minecraft.util;
public class IChatComponent {public String text; public IChatComponent(String s){text=s;} public String getUnformattedText(){return text;} }''',
    'net/minecraft/util/EnumChatFormatting.java': '''package net.minecraft.util;
public class EnumChatFormatting {public static String getTextWithoutFormattingCodes(String s){return s.replaceAll("§.","");} }''',
    'net/minecraft/client/Minecraft.java': '''package net.minecraft.client;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.entity.Player;
import net.minecraft.world.World;
public class Minecraft {
 private static final Minecraft INSTANCE=new Minecraft();
 public World theWorld=new World(); public Player thePlayer=new Player(); public Object currentScreen;
 public NetHandlerPlayClient net=new NetHandlerPlayClient();
 public static Minecraft getMinecraft(){return INSTANCE;}
 public NetHandlerPlayClient getNetHandler(){return thePlayer==null ? null : net;}
}''',
    'net/minecraft/world/World.java': '''package net.minecraft.world;
public class World {public java.util.List<Object> loadedEntityList=new java.util.ArrayList<Object>(); }''',
    'net/minecraft/entity/Player.java': '''package net.minecraft.entity;
public class Player {
 public Inventory inventory=new Inventory(); public String getName(){return "Self";}
 public java.util.UUID getUniqueID(){return new java.util.UUID(0,1);}
 public static class Inventory {public net.minecraft.item.ItemStack[] armorInventory={new net.minecraft.item.ItemStack()};}
}''',
    'net/minecraft/client/network/NetHandlerPlayClient.java': '''package net.minecraft.client.network;
import net.minecraft.network.NetworkManager;
public class NetHandlerPlayClient {
 public NetworkManager manager=new NetworkManager();
 public NetworkManager getNetworkManager(){return manager;}
 public NetworkPlayerInfo getPlayerInfo(java.util.UUID u){return null;}
}''',
    'net/minecraft/client/network/NetworkPlayerInfo.java': '''package net.minecraft.client.network;
public class NetworkPlayerInfo {
 public Profile getGameProfile(){return null;}
 public static class Profile {public String getName(){return "Self";} }
}''',
    'net/minecraft/network/NetworkManager.java': '''package net.minecraft.network;
public class NetworkManager {public boolean open=true;public boolean isChannelOpen(){return open;} }''',
    'net/minecraft/item/ItemStack.java': '''package net.minecraft.item; public class ItemStack {}''',
    'net/minecraft/entity/Entity.java': '''package net.minecraft.entity;
public class Entity {public String getCustomNameTag(){return "";} }''',
    'net/minecraft/entity/item/EntityArmorStand.java': '''package net.minecraft.entity.item;
public class EntityArmorStand extends net.minecraft.entity.Entity {}''',
    'com/bedwarsqol/ornithe/ModEvents.java': '''package com.bedwarsqol.ornithe;
import com.bedwarsqol.event.EventDispatcher;
import com.bedwarsqol.feature.SessionChatLine;
public final class ModEvents {
 public static final EventDispatcher<SessionChatLine.Kind> GAME_LINE=new EventDispatcher<>();
 public static <E> boolean post(EventDispatcher<E> d,E e){return d.post(e);}
}''',
    'org/lwjgl/input/Keyboard.java': '''package org.lwjgl.input;
public class Keyboard {public static final int KEYBOARD_SIZE=256; public static boolean isKeyDown(int c){return false;} }''',
    'org/lwjgl/input/Mouse.java': '''package org.lwjgl.input;
public class Mouse {public static int getButtonCount(){return 3;} public static boolean isButtonDown(int c){return false;} }''',
}

PROBE = r'''import com.bedwarsqol.feature.*;
import com.bedwarsqol.ornithe.ChatReceivedEvent;
import com.bedwarsqol.stats.HypixelContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.entity.Player;
import net.minecraft.world.World;
import net.minecraft.util.IChatComponent;

public class SessionAdapterProbe {
 static final Minecraft MC=Minecraft.getMinecraft();
 static final SessionStatsWatch WATCH=new SessionStatsWatch();
 static final SessionStats CORE=SessionStatsWatch.core();
 static void chat(String s){WATCH.onChat(new ChatReceivedEvent((byte)0,new IChatComponent(s)));}
 static void title(String s){SessionStatsWatch.onTitle(s);}
 static void ticks(){for(int i=0;i<10;i++)WATCH.onClientTick();}
 static void completed(){chat("Opponent was killed by Self.");title("VICTORY!");tally(1,1,1);}
 static void resetLoggedOnce(String reason){
  ticks();int count=0;
  for(String line:DiagLog.lines)if(line.equals("session: reset reason="+reason))count++;
  if(count!=1)throw new AssertionError("reset must log once: "+reason+" count="+count);
 }
 static void tally(int g,int w,int k) {
  if(CORE.games()!=g || CORE.winstreak()!=w || CORE.kills()!=k)
   throw new AssertionError("expected games="+g+" streak="+w+" kills="+k+"; actual "+CORE.games()+","+CORE.winstreak()+","+CORE.kills());
 }
 public static void main(String[] args) {
  String test=args[0];
  if(test.equals("raw-hidden-chat")) {chat("Opponent was killed by Self.");chat("Red - Self");tally(1,1,1);}
  else if(test.equals("raw-hidden-title")) {chat("Opponent was killed by Self.");title("VICTORY!");tally(1,1,1);}
  else if(test.equals("world-gap")) {
   completed();tally(1,1,1);NetHandlerPlayClient net=MC.net;
   MC.theWorld=null;MC.thePlayer=null;MC.net=null;ticks();tally(1,1,1);
   MC.theWorld=new World();MC.thePlayer=new Player();MC.net=net;ticks();tally(1,1,1);
  }
  else if(test.equals("disconnect-stale-host")) {
   completed();MC.net.manager.open=false;MC.theWorld=null;MC.thePlayer=null;MC.net=null;ticks();tally(0,0,0);resetLoggedOnce("closed");
  }
  else if(test.equals("disconnect-world-still-present")) {completed();MC.net.manager.open=false;ticks();tally(0,0,0);resetLoggedOnce("closed");}
  else if(test.equals("offserver")) {completed();HypixelContext.hypixel=false;ticks();tally(0,0,0);resetLoggedOnce("offhost");}
  else if(test.equals("replacement-connection")) {completed();MC.net=new NetHandlerPlayClient();ticks();tally(0,0,0);resetLoggedOnce("replaced");}
  else if(test.equals("actionbar")) {
   ticks();WATCH.onChat(new ChatReceivedEvent((byte)2,new IChatComponent("Opponent was killed by Self.")));tally(0,0,0);
  }
  else if(test.equals("chat-and-title")) {completed();chat("Red - Self");chat("1st Killer - Self - 1 Kills");title("VICTORY!");tally(1,1,1);}
  else if(test.equals("nick")) {chat("You are now nicked as Disguise!");chat("Opponent was killed by Disguise.");title("VICTORY!");tally(1,1,1);}
  else throw new AssertionError("unknown test "+test);
  System.out.println("PASS "+test);
 }
}'''

CASES = ['raw-hidden-chat', 'raw-hidden-title', 'world-gap', 'disconnect-stale-host',
         'disconnect-world-still-present', 'offserver', 'replacement-connection',
         'actionbar', 'chat-and-title', 'nick']


def java_tool(name):
    if os.environ.get('JAVA_HOME'):
        candidate = Path(os.environ['JAVA_HOME']) / 'bin' / name
        if candidate.is_file():
            return str(candidate)
    found = shutil.which(name)
    if not found:
        raise SystemExit('Missing JDK tool: ' + name)
    return found


def main():
    cases = sys.argv[1:] or CASES
    failures = []
    with tempfile.TemporaryDirectory(prefix='session-adapter-tests-') as tmp:
        work = Path(tmp)
        source_paths = []
        for name, body in dict(STUBS, **{'SessionAdapterProbe.java': PROBE}).items():
            path = work / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(body, encoding='utf-8')
            source_paths.append(str(path))
        common = ROOT / 'common/src/main/java/com/bedwarsqol'
        ornithe = ROOT / 'ornithe/src/main/java/com/bedwarsqol'
        production = [common / 'feature' / name for name in
                      ['SessionStats.java', 'SessionChatLine.java', 'SessionHoldKey.java', 'GameChatLine.java']]
        production += [common / 'event' / name for name in
                       ['CancelableEvent.java', 'EventDispatcher.java', 'EventPriority.java']]
        production += [ornithe / 'ornithe/ChatReceivedEvent.java', ornithe / 'feature/SessionStatsWatch.java']
        classes = work / 'classes'
        classes.mkdir()
        subprocess.run([java_tool('javac'), '-encoding', 'UTF-8', '-source', '8', '-target', '8',
                        '-Xlint:-options', '-d', str(classes)] + source_paths + list(map(str, production)), check=True)
        for case in cases:
            result = subprocess.run([java_tool('java'), '-cp', str(classes), 'SessionAdapterProbe', case],
                                    text=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
            if result.returncode:
                failures.append(case)
                print('FAIL ' + case)
                print(result.stderr.strip())
            else:
                print(result.stdout.strip())
    print(str(len(failures)) + ' failed')
    return 1 if failures else 0


if __name__ == '__main__':
    sys.exit(main())
