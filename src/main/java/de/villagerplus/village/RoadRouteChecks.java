package de.villagerplus.village;

import de.villagerplus.VillagerPlus;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BellBlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/** Isolated world regressions for persisted, bounded overland-route geometry. */
public final class RoadRouteChecks {
 private RoadRouteChecks() { }

 /** No world access: same waypoint geometry, now with one saved-key lookup per point. */
 private static int decodeParity() {
  BlockPos a=new BlockPos(200,68,200),b=a.offset(620,7,3);
  String key="decode-probe",pointPrefix=key+":routePoint:";
  int count=626;
  class Counted extends HashMap<String,Long> {
   int reads;
   @Override public Long get(Object name) {
    if(name instanceof String k&&k.startsWith(pointPrefix))reads++;
    return super.get(name);
   }
  }
  var stored=new Counted();
  stored.put(key+":routeGeometry",4L);
  stored.put(key+":routeCount",(long)count);
  stored.put(key+":routeFrom",a.asLong());stored.put(key+":routeTo",b.asLong());
  for(int i=0;i<count;i++)stored.put(pointPrefix+i,a.offset(i,1+i%3,i%4).asLong());
  var prior=new BlockPos[count];
  int length=RoadRoute.length(stored,key,a,b);
  for(int i=0;i<=length;i++)prior[i]=RoadRoute.point(stored,key,a,b,i);
  int oldReads=stored.reads;
  stored.reads=0;
  var decoded=RoadRoute.decodePoints(stored,key,a,b);
  require(decoded.length()==length&&java.util.stream.IntStream.range(0,count).allMatch(i->prior[i].equals(decoded.point(i))),
   "decoded forward road exactly matches every persisted point's old coordinates");
  require(oldReads==count+count*(2*count+1)&&stored.reads==count,
   "625-step saved path preserves outputs with "+oldReads+" → "+stored.reads+" point-key reads");
  var reverse=RoadRoute.decodePoints(stored,key,b,a);
  require(matchesOld(stored,key,b,a)&&reverse.point(0).getY()==b.getY()&&reverse.point(-10).equals(reverse.point(0))
   &&reverse.point(count+10).equals(reverse.point(count-1)),
   "reversed canonical map keeps caller Y and clamps both out-of-range ends");
  Map<String,Long> partial=new HashMap<>(stored);partial.remove(pointPrefix+155);
  Map<String,Long> stale=new HashMap<>(stored);stale.put(key+":routeTo",b.east().asLong());
  Map<String,Long> legacy=new HashMap<>();
  legacy.put(key+":routeGeometry",2L);legacy.put(key+":routeCount",0L);
  legacy.put(key+":routeFrom",a.asLong());legacy.put(key+":routeTo",b.asLong());
  require(matchesOld(stored,key,a,a)&&matchesOld(partial,key,a,b)&&matchesOld(stale,key,b,a)
   &&matchesOld(legacy,key,a,b)&&matchesOld(Map.of(),key,b,a)&&matchesOld(null,key,a,b),
   "partial/stale/default/explicit legacy and zero-length maps retain exact old fallback");
  System.out.println("VP_D05_ROUTE_DECODE nodes="+count+" point_reads_before="+oldReads+" point_reads_after="+count);
  return 4;
 }

 private static boolean matchesOld(Map<String,Long> state,String key,BlockPos a,BlockPos b) {
  var decoded=RoadRoute.decodePoints(state,key,a,b);
  int length=RoadRoute.length(state,key,a,b);
  if(decoded.length()!=length)return false;
  for(int index=-1;index<=length+1;index++)
   if(!decoded.point(index).equals(RoadRoute.point(state,key,a,b,index)))return false;
  return true;
 }

 /** Integration API: run on a dedicated synthetic development-world pad; all touched blocks are restored. */
 public static int run(ServerLevel level,BlockPos origin) {
  Map<BlockPos,BlockState> before=new LinkedHashMap<>();
  snapshotPad(level,before,origin);
  int checks=decodeParity();
  try {
   require(RoadRoute.withinDetourBudget(320,353,625),"a route at the detour budget is still explored");checks++;
   require(!RoadRoute.withinDetourBudget(320,354,625),"a frontier unable to finish within the detour budget is pruned");checks++;
   checks+=permanentDistanceChecks(origin);
   buildPad(level,origin);
   checks+=dryGorgeBridgeCheck(level,origin,before);
   buildPad(level,origin);
   BlockPos west=origin.west(18),east=origin.east(18);
   BlockPos westBell=west.above(2),eastBell=east.above(2);
   for(BlockPos bell:java.util.List.of(westBell,eastBell)) {
    level.setBlock(bell.below(),Blocks.DEEPSLATE_BRICKS.defaultBlockState(),3);
    level.setBlock(bell,Blocks.BELL.defaultBlockState(),3);
   }
   String podiumRoute="road-route-check:bell-podium";
   Map<String,Long> podium=new HashMap<>();
   require(RoadRoute.ensure(level,westBell,eastBell,podium,podiumRoute,null,null),
    "normally reachable one-step bell podiums do not trap either route endpoint");checks++;
   require(level.getBlockState(westBell).is(Blocks.BELL)&&level.getBlockState(eastBell).is(Blocks.BELL)
      &&level.getBlockState(westBell.below()).is(Blocks.DEEPSLATE_BRICKS)
      &&level.getBlockState(eastBell.below()).is(Blocks.DEEPSLATE_BRICKS),
    "link geometry does not move bells or edit their protected podiums");checks++;
   buildPad(level,origin);
   checks+=roofBellStreetCheck(level,origin);
   buildPad(level,origin);
   String rejectedKey="road-route-check:rejected-bridge";
   String rejectedBridge=rejectedKey+":bridge:1:0";
   Map<String,Long> rejectedBridgeState=new HashMap<>();
   rejectedBridgeState.put(rejectedBridge,(long)origin.getY());
   require(!Roads.rememberBridgePlan(rejectedBridgeState,rejectedBridge,origin.getY(),null)
     &&!rejectedBridgeState.containsKey(rejectedBridge),
    "a rejected bridge plan clears its unbuilt deck marker");checks++;
   require(!Roads.routeCursorHasWork(level,rejectedBridgeState,rejectedKey,west,east,1),
    "a rejected bridge plan does not suppress a safe route replan");checks++;
   String routeKey="road-route-check:detour";
   Map<String,Long> persisted=new HashMap<>();
   // A steep, paved-material mound tests the longitudinal grade rule independently of the wall.
   for(int z=-2;z<=2;z++)for(int y=1;y<=3;y++)
    level.setBlock(origin.offset(8,y,z),Blocks.DIRT.defaultBlockState(),3);
   // A short building wall blocks the direct line but leaves a bounded, loaded bypass.
   for(int z=-2;z<=2;z++)for(int y=1;y<=3;y++)
    level.setBlock(origin.offset(0,y,z),Blocks.BRICKS.defaultBlockState(),3);
   require(RoadRoute.ensure(level,west,east,persisted,routeKey,null,null),"bounded planner finds a route around a building wall");checks++;
   int length=RoadRoute.length(persisted,routeKey,west,east);
   require(length>Roads.routeLength(west,east),"the obstruction produces a real detour");checks++;

   Set<BlockPos> union=new HashSet<>();BlockPos previous=null;Set<BlockPos> previousLanes=Set.of();
   for(int i=0;i<=length;i++) {
    BlockPos forward=RoadRoute.point(persisted,routeKey,west,east,i);
    BlockPos reverse=RoadRoute.point(persisted,routeKey,east,west,length-i);
    require(forward.getX()==reverse.getX()&&forward.getZ()==reverse.getZ(),"stored route is exactly reversible at step "+i);checks++;
    if(previous!=null) {
     int dx=Math.abs(forward.getX()-previous.getX()),dz=Math.abs(forward.getZ()-previous.getZ());
     require(dx+dz==1,"route uses only four-neighbor steps at "+i);checks++;
    }
    boolean alongX=RoadRoute.alongX(persisted,routeKey,west,east,i);
    Set<BlockPos> lanes=new HashSet<>();int low=Integer.MAX_VALUE,high=Integer.MIN_VALUE;
    for(int side=-1;side<=1;side++) {
     int x=forward.getX()+(alongX?0:side),z=forward.getZ()+(alongX?side:0);
     RoadClearing.Column column=RoadClearing.column(level,null,x,z,new HashMap<>(),"route-check");
     require(column!=null,"each route section has three inspectable lanes");checks++;
     low=Math.min(low,column.ground().getY());high=Math.max(high,column.ground().getY());
     BlockState ground=level.getBlockState(column.ground());
     require(!ground.is(Blocks.BRICKS),"no lane is routed through the building footprint");checks++;
     lanes.add(new BlockPos(x,0,z));union.add(new BlockPos(x,0,z));
    }
    require(high-low<=1,"three-lane cross-section has at most one block of crossfall");checks++;
    if(!previousLanes.isEmpty()) {
     for(BlockPos lane:previousLanes) {
      boolean connected=lanes.stream().anyMatch(next->Math.abs(lane.getX()-next.getX())+Math.abs(lane.getZ()-next.getZ())<=1);
      require(connected,"lane edge has no gap at a straight or curved join");checks++;
     }
    }
    require(RoadRoute.gradeSafe(level,persisted,routeKey,west,east,i),"longitudinal profile stays within one block per step at "+i);checks++;
    previous=forward;previousLanes=lanes;
   }
   require(!union.isEmpty(),"detoured road exposes a nonempty three-lane footprint");checks++;

   // A saved path and in-progress cursor survive a codec-like map copy unchanged.
   persisted.put(routeKey,(long)Math.min(5,length/2));persisted.put(routeKey+":start",0L);
   Map<String,Long> reloaded=new HashMap<>(Map.copyOf(persisted));long savedCursor=reloaded.get(routeKey);
   require(RoadRoute.ensure(level,east,west,reloaded,routeKey,null,null),"reloaded canonical geometry is accepted from the opposite endpoint");checks++;
   require(reloaded.get(routeKey)==savedCursor&&RoadRoute.length(reloaded,routeKey,west,east)==length,
    "reloading the route does not change its cursor or length");checks++;
   for(int i=0;i<=length;i++) {
    BlockPos a=RoadRoute.point(reloaded,routeKey,west,east,i),b=RoadRoute.point(reloaded,routeKey,east,west,length-i);
    require(a.getX()==b.getX()&&a.getZ()==b.getZ(),"reloaded route remains exactly reversible at "+i);checks++;
   }

   // Old paid line progress must keep the old Manhattan route, even when a newer detour is possible.
   String legacyKey="road-route-check:legacy";Map<String,Long> legacy=new HashMap<>();
   legacy.put(legacyKey,9L);legacy.put(legacyKey+":start",4L);
   require(RoadRoute.ensure(level,west,east,legacy,legacyKey,null,null),"legacy route cursor is retained");checks++;
   int legacyLength=Roads.routeLength(west,east);
   require(legacy.get(legacyKey)==9L&&RoadRoute.length(legacy,legacyKey,west,east)==legacyLength,
    "paid legacy cursor and Manhattan length are unchanged");checks++;
   for(int i=0;i<=legacyLength;i++) {
    BlockPos expected=Roads.legacyRoutePoint(west,east,i,legacyLength),actual=RoadRoute.point(legacy,legacyKey,west,east,i);
    require(expected.equals(actual),"legacy path remains unchanged at "+i);checks++;
   }

   // Unknown terrain is planned as unknown without requesting/loading its chunk.
   // Keep both endpoints beyond the loaded fixture pad so real terrain just outside the pad
   // cannot affect this no-force-load assertion.
   BlockPos remoteStart=origin.east(800),remoteEnd=origin.east(1390);
   boolean remoteStartWasLoaded=level.hasChunkAt(remoteStart),remoteWasLoaded=level.hasChunkAt(remoteEnd);
   Map<String,Long> remote=new HashMap<>();
   require(RoadRoute.ensure(level,remoteStart,remoteEnd,remote,"road-route-check:remote",null,null),
    "planner can persist geometry while a distant route segment is unknown");checks++;
   require(level.hasChunkAt(remoteStart)==remoteStartWasLoaded&&!remoteStartWasLoaded
    &&level.hasChunkAt(remoteEnd)==remoteWasLoaded&&!remoteWasLoaded,
    "planning an unknown remote segment never loads its chunk");checks++;

   // A fully loaded barrier seals the bounded search; a retry timestamp suppresses immediate repeat work.
   for(int z=-16;z<=16;z++)for(int y=1;y<=4;y++)
    level.setBlock(origin.offset(0,y,z),Blocks.BRICKS.defaultBlockState(),3);
   String failedKey="road-route-check:sealed";Map<String,Long> failed=new HashMap<>();
   BlockPos shortWest=origin.west(10),shortEast=origin.east(10);
   boolean sealedAccepted=RoadRoute.ensureWithRetry(level,shortWest,shortEast,failed,failedKey,null,null,10_000,false);
   StringBuilder sealedRoute=new StringBuilder();
   if(sealedAccepted)for(int cursor=0;cursor<=RoadRoute.length(failed,failedKey,shortWest,shortEast);cursor++) {
    BlockPos point=RoadRoute.point(failed,failedKey,shortWest,shortEast,cursor);
    if(cursor>0)sealedRoute.append(',');
    sealedRoute.append(point.getX()-origin.getX()).append(',').append(point.getZ()-origin.getZ());
   }
   require(!sealedAccepted,"fully observed sealed corridor returns a bounded no-path result"
    +" (accepted="+sealedAccepted+", geometry="+failed.getOrDefault(failedKey+":routeGeometry",0L)
    +", count="+failed.getOrDefault(failedKey+":routeCount",0L)+", retryAt="
    +failed.getOrDefault(failedKey+":routeRetryAt",0L)+", sections=["+sealedRoute+"])");checks++;
   long retryAt=failed.getOrDefault(failedKey+":routeRetryAt",0L);Map<String,Long> failedSnapshot=Map.copyOf(failed);
   require(retryAt>10_000,"failed geometry stores a future retry time");checks++;
   boolean repeatedAccepted=RoadRoute.ensureWithRetry(level,shortWest,shortEast,failed,failedKey,null,null,10_001,false);
   require(!repeatedAccepted&&failed.equals(failedSnapshot),"repeated call inside the retry window does not rerun or mutate the failed plan"
    +" (accepted="+repeatedAccepted+", before="+failedSnapshot+", after="+failed+")");checks++;
   return checks;
  } finally {
   before.forEach((pos,state)->level.setBlock(pos,state,3));
  }
 }

 private static int permanentDistanceChecks(BlockPos origin) {
  int checks=0;
  String key="far",peerKey="reverse";
  BlockPos boundary=origin.offset(320,30,320),far=origin.offset(321,30,320);
  require(!RoadRoute.freshRouteBeyondLimit(origin,boundary)&&RoadRoute.freshRouteBeyondLimit(origin,far)
   &&RoadRoute.freshRouteBeyondLimit(far,origin),"the new-plan bound is exactly 640 horizontal Manhattan, independent of elevation and direction");checks++;
  Map<String,Long> fresh=new HashMap<>(Map.of(key+":routeRetryAt",1_200L,key,3L,key+":start",3L));
  require(!RoadRoute.existingRouteCanResume(fresh,key,origin,far)
   &&!RoadRoute.ensureWithRetry(null,origin,far,fresh,key,null,null,1_000L,false)
   &&!RoadRoute.ensureWithRetry(null,origin,far,fresh,key,null,null,1_201L,false)
   &&fresh.equals(Map.of(key,3L,key+":start",3L)),
   "a permanently impossible fresh pair never needs a level or retry; an obsolete retry disappears without changing unpaid cursors");checks++;
  Map<String,Long> paid=new HashMap<>(Map.of(key,8L,key+":start",3L));
  require(RoadRoute.existingRouteCanResume(paid,key,origin,far)
   &&RoadRoute.ensureWithRetry(null,origin,far,paid,key,null,null,1_201L,false)
   &&paid.getOrDefault(key+":routeGeometry",0L)==2L&&paid.get(key)==8L,
   "an already-paid long route still restores its exact legacy geometry and cursor");checks++;
  Map<String,Long> opposite=new HashMap<>();
  require(RoadRoute.existingRouteCanResume(paid,key,far,origin)
   &&RoadRoute.ensureWithRetry(null,far,origin,opposite,peerKey,paid,key,1_201L,false)
   &&RoadRoute.existingRouteCanResume(opposite,peerKey,far,origin),
   "the reverse endpoint may still reuse a persisted long legacy route without searching or waiting");checks++;
  Map<String,Long> before=Map.copyOf(paid);
  require(!RoadRoute.replanShared(null,origin,far,paid,key,opposite,peerKey,1_203L)&&paid.equals(before),
   "an impossible fresh replan does not discard paid legacy geometry");checks++;
  return checks;
 }

 /** A roof bell remains the saved settlement identity, not a physical route endpoint. */
 private static int roofBellStreetCheck(ServerLevel level,BlockPos origin) {
  // More than two access radii keeps the two valid ground anchors distinct.
  BlockPos west=origin.west(22),east=origin.east(22);
  BlockPos westBell=west.above(4),eastBell=east.above(4);
  Map<BlockPos,BlockState> sources=new LinkedHashMap<>();
  for(BlockPos center:List.of(west,east)) {
   for(int dx=-1;dx<=1;dx++)for(int dz=-1;dz<=1;dz++)for(int y=1;y<=3;y++) {
    BlockPos roof=center.offset(dx,y,dz);
    level.setBlock(roof,Blocks.DEEPSLATE_BRICKS.defaultBlockState(),3);
    sources.put(roof,level.getBlockState(roof));
   }
   BlockPos bell=center.above(4);
   level.setBlock(bell,Blocks.BELL.defaultBlockState(),3);
   if(!(level.getBlockEntity(bell) instanceof BellBlockEntity entity))
    throw new IllegalStateException("Road route: roof fixture did not create its bell entity");
   entity.setAttached(VillagerPlus.VILLAGE,new VillageData());
   entity.setChanged();
   sources.put(bell,level.getBlockState(bell));
  }
  VillageRef westVillage=Roads.loadedVillage(level,westBell),eastVillage=Roads.loadedVillage(level,eastBell);
  require(westVillage!=null&&eastVillage!=null,"real roof bell entities register both synthetic villages");
  int checks=1;

  String key="road-route-check:ground-street";
  Map<String,Long> unverified=new HashMap<>();
  require(!RoadRoute.ensure(level,westBell,eastBell,unverified,key,null,null)&&unverified.isEmpty(),
   "a three-block-high roof without any validated nearby street cannot synthesize a fresh connection");checks++;

  // Same isolated roofs, but now both villages have a grounded, loaded existing street leading
  // toward the other village. These are source blocks, not newly paid route placements.
  for(int dx=3;dx<=13;dx++)for(int dz=-1;dz<=1;dz++) {
   for(BlockPos path:List.of(west.offset(dx,0,dz),east.offset(-dx,0,dz))) {
    level.setBlock(path,Blocks.DIRT_PATH.defaultBlockState(),3);
    sources.put(path,level.getBlockState(path));
   }
  }
  for(int dx=-8;dx<=8;dx++)for(int dz=-2;dz<=2;dz++) {
   BlockPos ground=origin.offset(dx,0,dz);
   sources.put(ground,level.getBlockState(ground));
  }
  Map<String,Long> forward=new HashMap<>(),reverse=new HashMap<>();
  require(RoadRoute.ensure(level,westBell,eastBell,forward,key,null,null),
   "a failed roof projection can use real loaded ground streets for a fresh route");checks++;
  require(RoadRoute.ensure(level,eastBell,westBell,reverse,key,null,null)&&forward.equals(reverse),
   "independently planning from the opposite roof bell produces the identical canonical saved geometry");checks++;
  BlockPos narrow=origin.south(22).above();
  level.setBlock(narrow.west().below(),Blocks.DEEPSLATE_BRICKS.defaultBlockState(),3);
  require(!RoadRoute.anchorLink(level,narrow,narrow.south()),
   "a safe personal walking track is not an anchor if an adjacent required road lane is protected");
  level.setBlock(narrow.west().below(),Blocks.GRASS_BLOCK.defaultBlockState(),3);
  require(RoadRoute.anchorLink(level,narrow,narrow.south()),
   "the same approach is valid when both exposed three-lane cross sections fit natural terrain");
  checks+=2;

  int length=RoadRoute.length(forward,key,westBell,eastBell);
  BlockPos start=RoadRoute.point(forward,key,westBell,eastBell,0);
  BlockPos end=RoadRoute.point(forward,key,westBell,eastBell,length);
  require(length>0&&start.getX()>westBell.getX()&&end.getX()<eastBell.getX()
    &&streetGroundAt(level,start,westBell,origin.getY())&&streetGroundAt(level,end,eastBell,origin.getY()),
   "both route cursors begin inward, off the roof projection, over loaded ground at street height"
    +" (length="+length+", start="+start+", end="+end+")");checks++;
  for(int i=0;i<=length;i++) {
   require(RoadRoute.point(forward,key,westBell,eastBell,i).equals(
     RoadRoute.point(reverse,key,eastBell,westBell,length-i)),
    "street-based route reverses exactly at cursor "+i);
  }
  checks++;

  String paidKey=key+":paid";
  Map<String,Long> paid=new HashMap<>();
  paid.put(paidKey,9L);paid.put(paidKey+":start",4L);
  require(RoadRoute.ensure(level,westBell,eastBell,paid,paidKey,null,null),
   "previously paid bell-based route remains reusable after street access appears");checks++;
  int paidLength=Roads.routeLength(westBell,eastBell);
  require(paid.get(paidKey)==9L&&paid.get(paidKey+":start")==4L
    &&RoadRoute.length(paid,paidKey,westBell,eastBell)==paidLength,
   "street fallback leaves old paid cursor, skipped prefix and route length intact");checks++;
  for(int i=0;i<=paidLength;i++) {
   require(Roads.legacyRoutePoint(westBell,eastBell,i,paidLength).equals(
    RoadRoute.point(paid,paidKey,westBell,eastBell,i)),
    "street fallback never shifts a paid bell-based route at cursor "+i);
  }
  checks++;

  require(sources.entrySet().stream().allMatch(entry->level.getBlockState(entry.getKey()).equals(entry.getValue()))
    &&level.getBlockEntity(westBell)==westVillage.bellEntity()&&level.getBlockEntity(eastBell)==eastVillage.bellEntity(),
   "route planning preserves the original real bell entities, protected roofs and street blocks");checks++;
  return checks;
 }

 private static boolean streetGroundAt(ServerLevel level,BlockPos point,BlockPos bell,int groundY) {
  int distance=Math.abs(point.getX()-bell.getX())+Math.abs(point.getZ()-bell.getZ());
  BlockPos ground=new BlockPos(point.getX(),groundY,point.getZ());
  if(distance<7||distance>18||!de.villagerplus.world.LoadedColumns.ready(level,ground))return false;
  BlockState state=level.getBlockState(ground);
  return state.is(Blocks.GRASS_BLOCK)
   &&level.getBlockState(ground.above()).getCollisionShape(level,ground.above()).isEmpty()
   &&level.getBlockState(ground.above(2)).getCollisionShape(level,ground.above(2)).isEmpty();
 }

 private static int dryGorgeBridgeCheck(ServerLevel level,BlockPos origin,Map<BlockPos,BlockState> before) {
  for(int x=-2;x<=3;x++)for(int z=-1;z<=1;z++)for(int y=-10;y<=-2;y++) {
   BlockPos pos=origin.offset(x,y,z).immutable();level.getChunkAt(pos);before.putIfAbsent(pos,level.getBlockState(pos));
  }
  for(int x=-1;x<=2;x++)for(int z=-1;z<=1;z++) {
   for(int y=0;y>=-7;y--)level.setBlock(origin.offset(x,y,z),Blocks.AIR.defaultBlockState(),3);
   level.setBlock(origin.offset(x,-8,z),Blocks.STONE.defaultBlockState(),3);
   // The stone bed can anchor bridge supports, but gravel cannot be placed on it
   // because its own support cell is open air. This distinguishes bridgeability
   // from ordinary surface-paving eligibility.
   level.setBlock(origin.offset(x,-9,z),Blocks.AIR.defaultBlockState(),3);
  }

  BlockPos west=origin.west(10),east=origin.east(10);String key="road-route-check:dry-gorge";
  Map<String,Long> state=new HashMap<>();
  require(RoadRoute.ensure(level,west,east,state,key,null,null),"bounded planner finds the loaded dry-gorge crossing");
  int length=RoadRoute.length(state,key,west,east),spanned=0,checks=1;
  boolean directGorgeLine=length==Roads.routeLength(west,east);
  StringBuilder deckCursors=new StringBuilder(),routeSections=new StringBuilder();
  for(int cursor=0;cursor<=length;cursor++) {
   Integer deckY=RoadRoute.gorgeDeckY(state,key,west,east,cursor);
   Integer reverseY=RoadRoute.gorgeDeckY(state,key,east,west,length-cursor);
   require(java.util.Objects.equals(deckY,reverseY),"saved deck heights reverse with the shared route cursor");checks++;
   if(cursor>0)routeSections.append(',');
   BlockPos route=RoadRoute.point(state,key,west,east,cursor);
   if(route.getX()!=west.getX()+cursor||route.getZ()!=origin.getZ())directGorgeLine=false;
   routeSections.append(cursor).append('@').append(route.getX()-origin.getX()).append(',')
    .append(route.getZ()-origin.getZ()).append('=').append(deckY==null?"-":deckY);
   if(deckY==null)continue;
   if(deckCursors.length()>0)deckCursors.append(',');
   deckCursors.append(cursor).append('@').append(deckY);
   spanned++;
   require(deckY==origin.getY()&&route.getX()>=origin.getX()-2&&route.getX()<=origin.getX()+3,
    "dry-gorge deck profile includes both banks and stays level across the crossing");checks++;
   if(route.getX()<origin.getX()-1||route.getX()>origin.getX()+2)continue;
   for(int side=-1;side<=1;side++) {
    boolean alongX=RoadRoute.alongX(state,key,west,east,cursor);
    BlockPos deck=new BlockPos(route.getX()+(alongX?0:side),deckY,route.getZ()+(alongX?side:0));
    RoadBridge.Plan plan=RoadBridge.plan(level,deck);
    require(plan!=null&&plan.next()!=null&&plan.next().bridge()
      &&plan.next().paving().is(Blocks.SPRUCE_LOG)&&RoadBridge.validTask(level,plan.next()),
     "each lane exposes a safe, paid first support task from the gorge floor");checks++;
   }
  }
  require(spanned==6&&directGorgeLine,"the planner prefers the direct, bounded gorge bridge and persists its deck profile"
   +" (span="+spanned+"/6, routeLength="+length+", routeSections="+(length+1)+", deckCursors=["+deckCursors
   +"], directLine="+directGorgeLine+", sections=["+routeSections+"])");checks++;

  String legacyKey="road-route-check:legacy-gorge";Map<String,Long> legacy=new HashMap<>();
  require(RoadRoute.ensure(level,west,east,legacy,legacyKey,null,null,true),"older paid path keeps its Manhattan geometry");checks++;
  require(RoadRoute.ensureGorgeProfileAtCursor(level,legacy,legacyKey,west,east,8)
    &&RoadRoute.gorgeDeckY(legacy,legacyKey,west,east,8)!=null
    &&RoadRoute.gorgeDeckY(legacy,legacyKey,east,west,Roads.routeLength(west,east)-8)!=null,
   "an older route can persist the same safe deck profile when it reaches the steep edge");checks++;
  for(int x=-1;x<=2;x++)for(int z=-1;z<=1;z++) {
   require(level.getBlockState(origin.offset(x,0,z)).isAir()
     &&level.getBlockState(origin.offset(x,-8,z)).is(Blocks.STONE),
    "route planning leaves the gorge and its support beds untouched");checks++;
  }
  return checks;
 }

 private static void snapshotPad(ServerLevel level,Map<BlockPos,BlockState> before,BlockPos origin) {
  for(int x=-35;x<=35;x++)for(int z=-32;z<=32;z++)for(int dy=-1;dy<=4;dy++) {
   BlockPos pos=origin.offset(x,dy,z).immutable();level.getChunkAt(pos);before.putIfAbsent(pos,level.getBlockState(pos));
  }
 }

 private static void buildPad(ServerLevel level,BlockPos origin) {
  for(int x=-35;x<=35;x++)for(int z=-32;z<=32;z++) {
   level.setBlock(origin.offset(x,-1,z),Blocks.STONE.defaultBlockState(),3);
   level.setBlock(origin.offset(x,0,z),Blocks.GRASS_BLOCK.defaultBlockState(),3);
   for(int y=1;y<=4;y++)level.setBlock(origin.offset(x,y,z),Blocks.AIR.defaultBlockState(),3);
  }
 }

 private static void require(boolean condition,String message) {
  if(!condition)throw new IllegalStateException("Road route: "+message);
 }
}
