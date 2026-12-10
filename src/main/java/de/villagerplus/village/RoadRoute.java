package de.villagerplus.village;

import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;

/** Persistent, bounded, endpoint-order-independent horizontal geometry for overland routes. */
final class RoadRoute {
 private static final int MAX_MANHATTAN=640;
 private static final int MAX_EXTRA=48;
 private static final int MAX_DRY_GORGE_SPAN=16;
 private static final int MAX_GORGE_DEPTH=24;
 private static final int MARGIN=16;
 private static final int MAX_NODES=20_000;
 private static final boolean TRACE=net.fabricmc.loader.api.FabricLoader.getInstance().isDevelopmentEnvironment()
  &&Boolean.getBoolean("villagerplus.roadPlanDiagnostics");
 private static final String GEOMETRY="routeGeometry";
 private static final long STREET_GEOMETRY=4L;
 private static final String COUNT="routeCount";
 private static final String POINT="routePoint:";
 private static final String GORGE_Y="gorgeY:";
 private RoadRoute() { }

 static boolean ensure(ServerLevel level,BlockPos a,BlockPos b,Map<String,Long> state,String key,
                       Map<String,Long> otherState,String otherKey) {
  return ensure(level,a,b,state,key,otherState,otherKey,false);
 }

 static boolean ensure(ServerLevel level,BlockPos a,BlockPos b,Map<String,Long> state,String key,
                       Map<String,Long> otherState,String otherKey,boolean preserveLegacy) {
  if(validStored(state,key,a,b))return true;
  if(validLegacy(state,key,a,b))return true;
  boolean localLegacy=preserveLegacy||state.getOrDefault(key,0L)>state.getOrDefault(key+":start",0L);
  if(localLegacy) {
   List<BlockPos> old=legacy(a,b);if(old==null){storeLegacy(state,key,a,b);return true;}
   store(state,key,a,b,old,2L,Map.of());return true;
  }
  // If the peer has already picked its path, reuse the same canonical sequence.
  if(otherState!=null&&otherKey!=null&&validStored(otherState,otherKey,a,b)) {
   copy(otherState,otherKey,state,key);
   return true;
  }
  if(otherState!=null&&otherKey!=null&&validLegacy(otherState,otherKey,a,b)) {
   storeLegacy(state,key,a,b);return true;
  }
  // Routes with paid progress from before geometry persistence keep their original X-then-Z line.
  boolean legacy=otherState!=null&&otherKey!=null
   &&otherState.getOrDefault(otherKey,0L)>otherState.getOrDefault(otherKey+":start",0L);
  List<BlockPos> legacyPoints=legacy?legacy(a,b):null;
  RoutePlan planned=legacy?(legacyPoints==null?null:new RoutePlan(legacyPoints,Map.of(),false)):plan(level,a,b,true);
  if(planned==null)return false;
  store(state,key,a,b,planned.points(),legacy?2L:planned.streetAnchored()?STREET_GEOMETRY:3L,planned.gorgeDeckYs());
  return true;
 }

 /** Diplomacy may link farther villages; this is only the horizontal limit for fresh road geometry. */
 static boolean freshRouteBeyondLimit(BlockPos a,BlockPos b) {
  return Math.abs((long)a.getX()-b.getX())+Math.abs((long)a.getZ()-b.getZ())>MAX_MANHATTAN;
 }

 /** An existing endpoint may already hold geometry, or paid progress from before it was saved. */
 static boolean existingRouteCanResume(Map<String,Long> state,String key,BlockPos a,BlockPos b) {
  return state!=null&&key!=null&&(validStored(state,key,a,b)||validLegacy(state,key,a,b)
   ||state.getOrDefault(key,0L)>state.getOrDefault(key+":start",0L));
 }

 static boolean ensureWithRetry(ServerLevel level,BlockPos a,BlockPos b,Map<String,Long> state,String key,
                                Map<String,Long> otherState,String otherKey,long now,boolean preserveLegacy) {
  String retryKey=key+":routeRetryAt";
  if(freshRouteBeyondLimit(a,b)) {
   // Clear obsolete misses, but still let ensure recover qualifying local or saved peer routes.
   // Its fresh plan is unreachable at this fixed endpoint distance.
   state.remove(retryKey);
   return (preserveLegacy||existingRouteCanResume(state,key,a,b)||existingRouteCanResume(otherState,otherKey,a,b))
    &&ensure(level,a,b,state,key,otherState,otherKey,preserveLegacy);
  }
  if(state.getOrDefault(retryKey,0L)>now) {
   if(validStored(state,key,a,b)||validLegacy(state,key,a,b)) {
    state.remove(retryKey);return true;
   }
   boolean localPaidProgress=preserveLegacy
    ||state.getOrDefault(key,0L)>state.getOrDefault(key+":start",0L);
   boolean peerRouteAvailable=otherState!=null&&otherKey!=null
    &&(validStored(otherState,otherKey,a,b)||validLegacy(otherState,otherKey,a,b)
     ||otherState.getOrDefault(otherKey,0L)>otherState.getOrDefault(otherKey+":start",0L));
   // During cooldown, restore only already-paid/saved geometry. Do not rerun A* or
   // synthesize a fresh legacy path for a failed, empty route.
   if(localPaidProgress||peerRouteAvailable) {
    if(ensure(level,a,b,state,key,otherState,otherKey,preserveLegacy)) {
     state.remove(retryKey);return true;
    }
   }
   return false;
  }
  if(ensure(level,a,b,state,key,otherState,otherKey,preserveLegacy)) {
   state.remove(retryKey);return true;
  }
  state.put(retryKey,now+200);return false;
 }

 static boolean replanShared(ServerLevel level,BlockPos a,BlockPos b,Map<String,Long> state,String key,
                             Map<String,Long> otherState,String otherKey,long now) {
  // A fresh replan cannot fit, and must not clear an existing long legacy route.
  if(freshRouteBeyondLimit(a,b))return false;
  // A validated street route cannot be replaced by an incompatible bell-only
  // replan. Leave it intact until its first blocked lane can be revalidated.
  if(state.getOrDefault(key+":"+GEOMETRY,0L)==STREET_GEOMETRY&&validStored(state,key,a,b)
   ||otherState!=null&&otherKey!=null&&otherState.getOrDefault(otherKey+":"+GEOMETRY,0L)==STREET_GEOMETRY
    &&validStored(otherState,otherKey,a,b))return false;
  clearGeometry(state,key);if(otherState!=null&&otherKey!=null)clearGeometry(otherState,otherKey);
  RoutePlan planned=plan(level,a,b,false);
  if(planned==null) {
   state.put(key+":routeRetryAt",now+200);
   if(otherState!=null&&otherKey!=null)otherState.put(otherKey+":routeRetryAt",now+200);
   return false;
  }
  store(state,key,a,b,planned.points(),3L,planned.gorgeDeckYs());
  if(otherState!=null&&otherKey!=null)store(otherState,otherKey,a,b,planned.points(),3L,planned.gorgeDeckYs());
  return true;
 }

 static void clearGeometry(Map<String,Long> state,String key) {
  String prefix=key+":";
  state.keySet().removeIf(name->name.equals(prefix+GEOMETRY)||name.equals(prefix+COUNT)
   ||name.equals(prefix+"routeFrom")||name.equals(prefix+"routeTo")||name.equals(prefix+"routeRetryAt")
   ||name.startsWith(prefix+POINT)||name.startsWith(prefix+GORGE_Y));
 }

 private static void store(Map<String,Long> state,String key,BlockPos a,BlockPos b,List<BlockPos> points,long version,
                           Map<Integer,Integer> gorgeDeckYs) {
  BlockPos low=a.asLong()<=b.asLong()?a:b,high=a.asLong()<=b.asLong()?b:a;
  state.put(key+":routeFrom",low.asLong());state.put(key+":routeTo",high.asLong());state.put(key+":"+GEOMETRY,version);
  state.put(key+":"+COUNT,(long)points.size());
  for(int i=0;i<points.size();i++)state.put(key+":"+POINT+i,points.get(i).asLong());
  state.keySet().removeIf(name->name.startsWith(key+":"+GORGE_Y));
  for(var entry:gorgeDeckYs.entrySet())state.put(key+":"+GORGE_Y+entry.getKey(),entry.getValue().longValue());
 }

 private static void storeLegacy(Map<String,Long> state,String key,BlockPos a,BlockPos b) {
  BlockPos low=a.asLong()<=b.asLong()?a:b,high=a.asLong()<=b.asLong()?b:a;
  state.put(key+":routeFrom",low.asLong());state.put(key+":routeTo",high.asLong());state.put(key+":"+GEOMETRY,2L);
  state.put(key+":"+COUNT,0L);
  state.keySet().removeIf(name->name.startsWith(key+":"+GORGE_Y));
 }

 static int length(Map<String,Long> state,String key,BlockPos a,BlockPos b) {
  if(validLegacy(state,key,a,b))return Roads.routeLength(a,b);
  if(validStored(state,key,a,b))return Math.max(0,state.get(key+":"+COUNT).intValue()-1);
  return Roads.routeLength(a,b);
 }

 static BlockPos point(Map<String,Long> state,String key,BlockPos a,BlockPos b,int cursor) {
  int length=length(state,key,a,b);int index=Math.max(0,Math.min(length,cursor));
  if(validStored(state,key,a,b)) {
   int canonical=a.asLong()<=b.asLong()?index:length-index;
   BlockPos saved=BlockPos.of(state.get(key+":"+POINT+canonical));
   return new BlockPos(saved.getX(),a.getY(),saved.getZ());
  }
  return Roads.legacyRoutePoint(a,b,index,length);
 }

 /**
  * One oriented snapshot for sequential reads of a candidate route. An invalid or partial saved
  * route has exactly the same legacy geometry as length()/point(); no new geometry is persisted.
  */
 static PointSequence decodePoints(Map<String,Long> state,String key,BlockPos a,BlockPos b) {
  PointSequence stored=decodeSavedPoints(state,key,a,b);
  return stored==null?new PointSequence(a,b,null,false):stored;
 }

 /** Read saved route geometry only; never infer a fresh legacy route for the board. */
 static PointSequence decodeSavedPoints(Map<String,Long> state,String key,BlockPos a,BlockPos b) {
  PointSequence stored=decodeStoredPoints(state,key,a,b);
  return stored!=null?stored:validLegacy(state,key,a,b)?new PointSequence(a,b,null,false):null;
 }

 /** Far linked caravans may use saved modern geometry only; never plan or infer a legacy line. */
 static PointSequence decodeModernCaravanPoints(Map<String,Long> state,String key,BlockPos a,BlockPos b) {
  int direct=Roads.routeLength(a,b);
  if(state==null||direct<=0||direct>MAX_MANHATTAN)return null;
  long geometry=state.getOrDefault(key+":"+GEOMETRY,0L);
  if(geometry!=3L&&geometry!=STREET_GEOMETRY)return null;
  PointSequence route=decodeStoredPoints(state,key,a,b);
  return route!=null&&route.length()>0&&route.length()<=direct+MAX_EXTRA
   &&horizontalDistance(a,route.point(0))<=CARAVAN_STREET_ENDPOINT_RADIUS
   &&horizontalDistance(b,route.point(route.length()))<=CARAVAN_STREET_ENDPOINT_RADIUS ? route:null;
 }

 private static final int CARAVAN_STREET_ENDPOINT_RADIUS=18;
 private static final int CARAVAN_BELL_PAVING_GAP=8;

 private static int horizontalDistance(BlockPos a,BlockPos b) {
  return Math.abs(a.getX()-b.getX())+Math.abs(a.getZ()-b.getZ());
 }

 /** Loaded physical proof for a far candidate only, not a way to repair or generate the road. */
 static boolean loadedPavedCaravanCorridor(ServerLevel level,PointSequence route,BlockPos a,BlockPos b) {
  if(route==null)return false;
  BlockPos previousPoint=null,previousFeet=null;
  boolean sawPaved=false,endedPaving=false;
  int leadingGap=0,trailingGap=0;
  for(int i=0;i<=route.length();i++) {
   BlockPos point=route.point(i);
   if(previousPoint!=null&&horizontalDistance(previousPoint,point)!=1
     ||!de.villagerplus.world.LoadedColumns.ready(level,point))return false;
   previousPoint=point;
   BlockPos feet=walkablePavedFeet(level,point);
   if(feet==null) {
    // Older bell-centred modern routes can finish paving at the actual village street, not the bell.
    // Allow only contiguous endpoint gaps, never holes, including in otherwise loaded chunks.
    if(!sawPaved) {
     if(++leadingGap>CARAVAN_BELL_PAVING_GAP||horizontalDistance(a,point)>CARAVAN_BELL_PAVING_GAP)return false;
    } else {
     if(++trailingGap>CARAVAN_BELL_PAVING_GAP||horizontalDistance(b,point)>CARAVAN_BELL_PAVING_GAP)return false;
     endedPaving=true;
    }
    continue;
   }
   if(endedPaving||previousFeet!=null&&Math.abs(feet.getY()-previousFeet.getY())>1)return false;
   sawPaved=true;
   previousFeet=feet;
  }
  return sawPaved;
 }

 private static PointSequence decodeStoredPoints(Map<String,Long> state,String key,BlockPos a,BlockPos b) {
  int count=storedPointCount(state,key,a,b);
  if(count==0)return null;
  boolean forward=a.asLong()<=b.asLong();
  BlockPos[] points=new BlockPos[count];
  for(int i=0;i<count;i++) {
   Long packed=state.get(key+":"+POINT+i);
   if(packed==null)return null;
   BlockPos saved=BlockPos.of(packed);
   points[forward?i:count-1-i]=new BlockPos(saved.getX(),a.getY(),saved.getZ());
  }
  long geometry=state.getOrDefault(key+":"+GEOMETRY,0L);
  return new PointSequence(a,b,points,geometry==3L||geometry==STREET_GEOMETRY);
 }

 static final class PointSequence {
  private final BlockPos from,to;
  private final BlockPos[] saved;
  private final int length;
  private final boolean modern;

  private PointSequence(BlockPos from,BlockPos to,BlockPos[] saved,boolean modern) {
   this.from=from;this.to=to;this.saved=saved;this.modern=modern;
   length=saved==null?Roads.routeLength(from,to):saved.length-1;
  }

  int length() { return length; }
  boolean modern() { return modern; }

  BlockPos point(int cursor) {
   int index=Math.max(0,Math.min(length,cursor));
   return saved==null?Roads.legacyRoutePoint(from,to,index,length):saved[index];
  }
 }

 /** Saved walking-surface block Y for a dry gorge span, oriented to the caller's cursor. */
 static Integer gorgeDeckY(Map<String,Long> state,String key,BlockPos a,BlockPos b,int cursor) {
  int length=length(state,key,a,b);if(cursor<0||cursor>length)return null;
  int canonical=a.asLong()<=b.asLong()?cursor:length-cursor;
  Long y=state.get(key+":"+GORGE_Y+canonical);
  return y==null?null:y.intValue();
 }

 /** Adds a safe saved bridge profile around a newly reached steep edge on an older route. */
 static boolean ensureGorgeProfileAtCursor(ServerLevel level,Map<String,Long> state,String key,
                                           BlockPos a,BlockPos b,int cursor) {
  BlockPos ownerBell=Roads.loadedVillage(level,a)==null?null:a;
  BlockPos peerBell=Roads.loadedVillage(level,b)==null?null:b;
  return ensureGorgeProfileAtCursor(level,state,key,a,b,cursor,ownerBell,peerBell);
 }

 static boolean ensureGorgeProfileAtCursor(ServerLevel level,Map<String,Long> state,String key,
                                           BlockPos a,BlockPos b,int cursor,BlockPos ownerBell,BlockPos peerBell) {
  if(gorgeDeckY(state,key,a,b,cursor)!=null)return false;
  int length=length(state,key,a,b);
  for(int edge=Math.max(0,cursor-1);edge<=Math.min(length-1,cursor);edge++) {
   BlockPos from=point(state,key,a,b,edge),to=point(state,key,a,b,edge+1);
   int dx=to.getX()-from.getX(),dz=to.getZ()-from.getZ();
   Column fromColumn=column(level,from.getX(),from.getZ(),a),toColumn=column(level,to.getX(),to.getZ(),a);
   // A legacy route may reach a gorge through a known but non-paveable floor cell.
   // Let dryGorgeAhead validate the high bank, all interior lanes, supports, and ownership.
   if(!fromColumn.known()||!toColumn.known()||Math.abs(fromColumn.y()-toColumn.y())<=1)continue;
   int startX,startZ,scanX,scanZ;
   if(fromColumn.y()>toColumn.y()) {startX=from.getX();startZ=from.getZ();scanX=dx;scanZ=dz;}
   else {startX=to.getX();startZ=to.getZ();scanX=-dx;scanZ=-dz;}
   GorgeCrossing crossing=dryGorgeAhead(level,startX,startZ,scanX,scanZ,a,b,new HashMap<>(),ownerBell,peerBell,true);
   if(crossing==null)continue;
   Map<Long,Integer> cursorByPoint=new HashMap<>();int first=Integer.MAX_VALUE,last=Integer.MIN_VALUE;
   for(int routeCursor=0;routeCursor<=length;routeCursor++) {
    BlockPos route=point(state,key,a,b,routeCursor);
    long pointKey=key(route.getX(),route.getZ());
    if(!crossing.deckByPoint().containsKey(pointKey))continue;
    cursorByPoint.put(pointKey,routeCursor);first=Math.min(first,routeCursor);last=Math.max(last,routeCursor);
   }
   if(cursorByPoint.size()!=crossing.deckByPoint().size()||last-first+1!=crossing.deckByPoint().size())continue;
   boolean contiguous=true;
   for(int routeCursor=first;routeCursor<=last;routeCursor++) {
    BlockPos route=point(state,key,a,b,routeCursor);
    if(!crossing.deckByPoint().containsKey(key(route.getX(),route.getZ()))) {contiguous=false;break;}
   }
   if(!contiguous)continue;
   for(var entry:crossing.deckByPoint().entrySet()) {
    Integer routeCursor=cursorByPoint.get(entry.getKey());
    if(routeCursor==null)continue;
    int canonical=a.asLong()<=b.asLong()?routeCursor:length-routeCursor;
    state.put(key+":"+GORGE_Y+canonical,entry.getValue().longValue());
   }
   if(gorgeDeckY(state,key,a,b,cursor)!=null)return true;
  }
  return false;
 }

 /** Returns the loaded paved surface's feet cell only when the centerline is physically walkable. */
 static BlockPos walkablePavedFeet(ServerLevel level,BlockPos routePoint) {
  BlockPos probe=new BlockPos(routePoint.getX(),routePoint.getY(),routePoint.getZ());
  if(!de.villagerplus.world.LoadedColumns.ready(level, probe))return null;
  int feetY=de.villagerplus.world.LoadedColumns.heightOrMinY(level, Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, routePoint.getX(), routePoint.getZ());
  if(feetY<=level.getMinY()||feetY>=level.getMaxY()-1)return null;
  BlockPos ground=new BlockPos(routePoint.getX(),feetY-1,routePoint.getZ());
  BlockPos feet=new BlockPos(routePoint.getX(),feetY,routePoint.getZ());
  BlockPos head=feet.above();
  if(!de.villagerplus.world.LoadedColumns.ready(level, ground)||!de.villagerplus.world.LoadedColumns.ready(level, feet)||!de.villagerplus.world.LoadedColumns.ready(level, head))return null;
  BlockState surface=level.getBlockState(ground);
  if(!isPavedRoad(surface)||surface.hasBlockEntity()||!surface.getFluidState().isEmpty()
   ||!surface.isFaceSturdy(level,ground,Direction.UP)
   ||!clearTravelCell(level,feet)||!clearTravelCell(level,head))return null;
  return feet;
 }

 private static boolean clearTravelCell(ServerLevel level,BlockPos pos) {
  BlockState state=level.getBlockState(pos);
  return state.getFluidState().isEmpty()&&state.getCollisionShape(level,pos).isEmpty();
 }

 private static boolean isPavedRoad(BlockState state) {
  return state.is(Blocks.GRAVEL)||state.is(Blocks.SMOOTH_SANDSTONE)||state.is(Blocks.SPRUCE_PLANKS);
 }

 static boolean alongX(Map<String,Long> state,String key,BlockPos a,BlockPos b,int cursor) {
  int length=length(state,key,a,b);if(length==0)return true;
  int canonical=a.asLong()<=b.asLong()?cursor:length-cursor;
  BlockPos here=point(state,key,a,b,cursor);
  int adjacent=canonical<length?canonical+1:canonical-1;
  int localAdjacent=a.asLong()<=b.asLong()?adjacent:length-adjacent;
  BlockPos next=point(state,key,a,b,localAdjacent);
  return here.getX()!=next.getX();
 }

 static boolean gradeSafe(ServerLevel level,Map<String,Long> state,String key,BlockPos a,BlockPos b,int cursor) {
  int length=length(state,key,a,b);int from=Math.max(0,cursor-1),to=Math.min(length,cursor+1);
  int previous=Integer.MIN_VALUE;
  for(int i=from;i<=to;i++) {
   BlockPos point=point(state,key,a,b,i);
   int endpointDistance=Math.min(Math.abs(point.getX()-a.getX())+Math.abs(point.getZ()-a.getZ()),
    Math.abs(point.getX()-b.getX())+Math.abs(point.getZ()-b.getZ()));
   if(endpointDistance<=8)continue;
   Column column=column(level,point.getX(),point.getZ(),a);
   if(!column.passable())return false;
   if(!column.known())continue;
   if(previous!=Integer.MIN_VALUE&&Math.abs(column.y()-previous)>1)return false;
   previous=column.y();
  }
  return true;
 }

 private static boolean validStored(Map<String,Long> state,String key,BlockPos a,BlockPos b) {
  int count=storedPointCount(state,key,a,b);
  if(count==0)return false;
  for(int i=0;i<count;i++)if(state.get(key+":"+POINT+i)==null)return false;
  return true;
 }

 private static int storedPointCount(Map<String,Long> state,String key,BlockPos a,BlockPos b) {
  if(state==null)return 0;
  long low=a.asLong()<=b.asLong()?a.asLong():b.asLong(),high=a.asLong()<=b.asLong()?b.asLong():a.asLong();
  long count=state.getOrDefault(key+":"+COUNT,0L);
  if(!(count>=1&&count<=MAX_MANHATTAN+MAX_EXTRA+1
   &&state.getOrDefault(key+":routeFrom",Long.MIN_VALUE)==low
   &&state.getOrDefault(key+":routeTo",Long.MIN_VALUE)==high
   &&state.containsKey(key+":"+POINT+"0")&&state.containsKey(key+":"+POINT+(count-1))))return 0;
  return (int)count;
 }

 private static boolean validLegacy(Map<String,Long> state,String key,BlockPos a,BlockPos b) {
  if(state==null||state.getOrDefault(key+":"+GEOMETRY,0L)!=2L||state.getOrDefault(key+":"+COUNT,-1L)!=0L)return false;
  long low=a.asLong()<=b.asLong()?a.asLong():b.asLong(),high=a.asLong()<=b.asLong()?b.asLong():a.asLong();
  return state.getOrDefault(key+":routeFrom",Long.MIN_VALUE)==low&&state.getOrDefault(key+":routeTo",Long.MIN_VALUE)==high;
 }

 private static void copy(Map<String,Long> from,String fromKey,Map<String,Long> to,String toKey) {
  to.keySet().removeIf(name->name.startsWith(toKey+":"+GORGE_Y));
  to.put(toKey+":"+GEOMETRY,from.getOrDefault(fromKey+":"+GEOMETRY,3L));
  to.put(toKey+":routeFrom",from.get(fromKey+":routeFrom"));to.put(toKey+":routeTo",from.get(fromKey+":routeTo"));
  long count=from.get(fromKey+":"+COUNT);to.put(toKey+":"+COUNT,count);
  for(int i=0;i<count;i++)to.put(toKey+":"+POINT+i,from.get(fromKey+":"+POINT+i));
  String sourcePrefix=fromKey+":"+GORGE_Y,targetPrefix=toKey+":"+GORGE_Y;
  for(var entry:from.entrySet())if(entry.getKey().startsWith(sourcePrefix))
   to.put(targetPrefix+entry.getKey().substring(sourcePrefix.length()),entry.getValue());
 }

 private static List<BlockPos> legacy(BlockPos a,BlockPos b) {
  int length=Roads.routeLength(a,b);if(length>MAX_MANHATTAN)return null;
  BlockPos low=a.asLong()<=b.asLong()?a:b,high=a.asLong()<=b.asLong()?b:a;
  List<BlockPos> result=new ArrayList<>(length+1);
  for(int i=0;i<=length;i++)result.add(Roads.legacyRoutePoint(low,high,i,length));
  return result;
 }

 private record Node(int x,int z,int g,int h) { int f(){return g+h;} }
 private record Cell(boolean passable,int y,boolean known) { }
 private record RoutePlan(List<BlockPos> points,Map<Integer,Integer> gorgeDeckYs,boolean streetAnchored) { }
 private record GorgeCrossing(int endX,int endZ,int distance,Map<Long,Integer> deckByPoint) { }

 private record RouteAttempt(RoutePlan plan,boolean endpointBlocked) { }

 private static RoutePlan plan(ServerLevel level,BlockPos a,BlockPos b,boolean allowStreetFallback) {
  BlockPos low=a.asLong()<=b.asLong()?a:b,high=a.asLong()<=b.asLong()?b:a;
  if(freshRouteBeyondLimit(low,high)||low.getX()==high.getX()&&low.getZ()==high.getZ())return null;
  VillageRef lowVillage=Roads.loadedVillage(level,low),highVillage=Roads.loadedVillage(level,high);
  BlockPos ownerBell=lowVillage==null?null:low,peerBell=highVillage==null?null:high;
  RouteAttempt first=search(level,low,high,ownerBell,peerBell,true);
  if(first.plan()!=null||!allowStreetFallback||!first.endpointBlocked()||lowVillage==null||highVillage==null)return first.plan();

  // Only a fresh route that runs aground at an endpoint may use actual street access.
  // Bell identity/order and the existing search and construction safeguards still apply.
  BlockPos lowAccess=RoadAccess.find(level,lowVillage,high),highAccess=RoadAccess.find(level,highVillage,low);
  if(lowAccess==null||highAccess==null||lowAccess.equals(highAccess))return null;
  return search(level,lowAccess,highAccess,ownerBell,peerBell,false).plan();
 }

 private static RouteAttempt search(ServerLevel level,BlockPos low,BlockPos high,BlockPos ownerBell,BlockPos peerBell,
                                    boolean bellExemption) {
  int distance=heuristic(low.getX(),low.getZ(),high.getX(),high.getZ());
  if(distance==0||distance>MAX_MANHATTAN)return new RouteAttempt(null,false);
  int minX=Math.min(low.getX(),high.getX())-MARGIN,maxX=Math.max(low.getX(),high.getX())+MARGIN;
  int minZ=Math.min(low.getZ(),high.getZ())-MARGIN,maxZ=Math.max(low.getZ(),high.getZ())+MARGIN;
  Map<Long,Cell> cells=new HashMap<>();Map<Long,Integer> cost=new HashMap<>();Map<Long,Long> parent=new HashMap<>();
  PriorityQueue<Node> open=new PriorityQueue<>(Comparator.comparingInt(Node::f).thenComparingInt(Node::h)
   .thenComparingInt(Node::x).thenComparingInt(Node::z));
  BlockPos searchStart=low,searchGoal=high;
  Column lowColumn=column(level,low.getX(),low.getZ(),low),highColumn=column(level,high.getX(),high.getZ(),high);
  if(lowColumn.known()&&highColumn.known()&&highColumn.y()>lowColumn.y()) {searchStart=high;searchGoal=low;}
  long start=key(searchStart.getX(),searchStart.getZ()),goal=key(searchGoal.getX(),searchGoal.getZ());
  cost.put(start,0);open.add(new Node(searchStart.getX(),searchStart.getZ(),0,
   heuristic(searchStart.getX(),searchStart.getZ(),searchGoal.getX(),searchGoal.getZ())));
  Map<Long,Integer> gorgeDeckByPoint=new HashMap<>();Set<Long> gorgeInterior=new HashSet<>();
  int visited=0,bestRemaining=distance;Node frontier=null;int[][] dirs={{1,0},{0,1},{-1,0},{0,-1}};
  while(!open.isEmpty()&&visited++<MAX_NODES) {
   Node node=open.poll();long current=key(node.x(),node.z());
   if(node.g()!=cost.getOrDefault(current,Integer.MAX_VALUE))continue;
   if(gorgeInterior.contains(current))continue;
   if(TRACE&&(frontier==null||node.h()<frontier.h()||node.h()==frontier.h()&&node.g()<frontier.g()))frontier=node;
   bestRemaining=Math.min(bestRemaining,node.h());
   if(current==goal)break;
   Cell here=cell(level,node.x(),node.z(),searchStart,searchGoal,cells,bellExemption);
   if(!here.passable())continue;
   for(int[] dir:dirs) {
    int x=node.x()+dir[0],z=node.z()+dir[1];if(x<minX||x>maxX||z<minZ||z>maxZ)continue;
    int h=heuristic(x,z,searchGoal.getX(),searchGoal.getZ());
    if(!withinDetourBudget(node.g()+1,h,distance))continue;
    Cell next=cell(level,x,z,searchStart,searchGoal,cells,bellExemption);
    if(here.known()&&next.known()&&Math.abs(next.y()-here.y())>1) {
     if(here.y()>next.y()) {
      GorgeCrossing crossing=dryGorgeAhead(level,node.x(),node.z(),dir[0],dir[1],searchStart,searchGoal,cells,
       ownerBell,peerBell,bellExemption);
      if(crossing!=null&&withinDetourBudget(node.g()+crossing.distance(),
         heuristic(crossing.endX(),crossing.endZ(),searchGoal.getX(),searchGoal.getZ()),distance)
        &&gorgeCrossSection(level,node.x(),node.z(),dir[0],dir[1],searchStart,ownerBell,peerBell)
        &&gorgeCrossSection(level,crossing.endX(),crossing.endZ(),dir[0],dir[1],searchStart,ownerBell,peerBell)) {
       boolean accepted=true;
       for(int step=1;step<=crossing.distance();step++) {
        long pointKey=key(node.x()+dir[0]*step,node.z()+dir[1]*step);int g=node.g()+step;
        if(g>=cost.getOrDefault(pointKey,Integer.MAX_VALUE)){accepted=false;break;}
       }
       if(accepted) {
        long previous=current;
        Integer startDeckY=crossing.deckByPoint().get(current);
        if(startDeckY!=null)gorgeDeckByPoint.put(current,startDeckY);
        for(int step=1;step<=crossing.distance();step++) {
         int px=node.x()+dir[0]*step,pz=node.z()+dir[1]*step;long pointKey=key(px,pz);int g=node.g()+step;
        cost.put(pointKey,g);parent.put(pointKey,previous);previous=pointKey;
         Integer deckY=crossing.deckByPoint().get(pointKey);if(deckY!=null)gorgeDeckByPoint.put(pointKey,deckY);
        if(step<crossing.distance()) {
         gorgeInterior.add(pointKey);
        }
       }
        open.add(new Node(crossing.endX(),crossing.endZ(),node.g()+crossing.distance(),
         heuristic(crossing.endX(),crossing.endZ(),searchGoal.getX(),searchGoal.getZ())));
       }
      }
     }
     continue;
    } // Abrupt terrain changes are allowed only as a validated bounded dry-gorge bridge.
    if(!next.passable())continue;
    if(!crossSection(level,node.x(),node.z(),dir[0],dir[1],searchStart,searchGoal,cells,bellExemption)
     ||!crossSection(level,x,z,dir[0],dir[1],searchStart,searchGoal,cells,bellExemption))continue;
    int g=node.g()+1;
    long nextKey=key(x,z);if(g>=cost.getOrDefault(nextKey,Integer.MAX_VALUE))continue;
    cost.put(nextKey,g);parent.put(nextKey,current);
    open.add(new Node(x,z,g,h));
   }
  }
  if(TRACE)org.slf4j.LoggerFactory.getLogger("VillagerPlusRoadPlan").info(
   "Route {} → {} result={} nodes={} queued={} columns={} remaining={}",searchStart.toShortString(),searchGoal.toShortString(),
   cost.containsKey(goal)?"found":open.isEmpty()?"exhausted":"budget",Math.min(visited,MAX_NODES),open.size(),cells.size(),bestRemaining);
  if(!cost.containsKey(goal)) {
   if(TRACE&&frontier!=null)traceFrontier(level,frontier,searchStart,searchGoal,distance,dirs,cells,cost,ownerBell,peerBell,bellExemption);
   return new RouteAttempt(null,open.isEmpty()&&(bestRemaining>=distance-MARGIN||bestRemaining<=MARGIN));
  }
  ArrayList<BlockPos> canonical=new ArrayList<>();long cursor=goal;
  for(int safety=0;safety<=MAX_MANHATTAN+MAX_EXTRA;safety++) {
   BlockPos packed=BlockPos.of(cursor);canonical.add(new BlockPos(packed.getX(),0,packed.getZ()));if(cursor==start)break;
   Long previous=parent.get(cursor);if(previous==null)return new RouteAttempt(null,false);cursor=previous;
  }
  BlockPos packedStart=BlockPos.of(start);
  if(!canonical.get(canonical.size()-1).equals(new BlockPos(packedStart.getX(),0,packedStart.getZ())))return new RouteAttempt(null,false);
  Collections.reverse(canonical);
  if(searchStart!=low)Collections.reverse(canonical);
  Map<Integer,Integer> gorgeDeckYs=new HashMap<>();
  for(int i=0;i<canonical.size();i++) {
   BlockPos p=canonical.get(i);Integer deckY=gorgeDeckByPoint.get(key(p.getX(),p.getZ()));
   if(deckY!=null)gorgeDeckYs.put(i,deckY);
  }
  return new RouteAttempt(new RoutePlan(List.copyOf(canonical),Map.copyOf(gorgeDeckYs),!bellExemption),false);
 }

 /** Read only on a failed opted-in dev search; never affect the runtime search. */
 private static void traceFrontier(ServerLevel level,Node at,BlockPos start,BlockPos end,int distance,int[][] dirs,
                                   Map<Long,Cell> cells,Map<Long,Integer> costs,BlockPos ownerBell,BlockPos peerBell,boolean bellExemption) {
  Cell here=cell(level,at.x(),at.z(),start,end,cells,bellExemption);
  List<String> edges=new ArrayList<>(4);
  for(int[] d:dirs) {
   int x=at.x()+d[0],z=at.z()+d[1],h=heuristic(x,z,end.getX(),end.getZ());
   Cell next=cell(level,x,z,start,end,cells,bellExemption);
   String reason;
   if(!withinDetourBudget(at.g()+1,h,distance))reason="detour";
   else if(here.known()&&next.known()&&Math.abs(next.y()-here.y())>1) {
    if(here.y()<=next.y())reason="uphill-step";
    else {
     GorgeCrossing crossing=dryGorgeAhead(level,at.x(),at.z(),d[0],d[1],start,end,cells,ownerBell,peerBell,bellExemption);
     reason=crossing==null?"downhill-no-gorge":withinDetourBudget(at.g()+crossing.distance(),
      heuristic(crossing.endX(),crossing.endZ(),end.getX(),end.getZ()),distance)?"gorge-candidate":"gorge-detour";
    }
   } else if(!next.passable())reason="surface";
   else if(!crossSection(level,at.x(),at.z(),d[0],d[1],start,end,cells,bellExemption))reason="origin-width";
   else if(!crossSection(level,x,z,d[0],d[1],start,end,cells,bellExemption))reason="destination-width";
   else reason=costs.containsKey(key(x,z))?"reachable":"not-enqueued";
   String surface=next.known()&&next.passable()?level.getBlockState(new BlockPos(x,next.y(),z)).getBlock().toString():"?";
   edges.add(x+","+next.y()+","+z+" "+surface+" "+reason);
  }
  org.slf4j.LoggerFactory.getLogger("VillagerPlusRoadPlan").info("Frontier at {},{},{} cost={} remaining={} edges={}",
   at.x(),here.y(),at.z(),at.g(),at.h(),edges);
 }

 private static GorgeCrossing dryGorgeAhead(ServerLevel level,int x,int z,int dx,int dz,BlockPos start,BlockPos end,
                                             Map<Long,Cell> cells,BlockPos ownerBell,BlockPos peerBell,boolean bellExemption) {
  Column startColumn=column(level,x,z,start);
  if(!startColumn.passable()||!startColumn.known()
   ||!gorgeCrossSection(level,x,z,dx,dz,start,ownerBell,peerBell))return null;
  for(int distance=2;distance<=MAX_DRY_GORGE_SPAN+1;distance++) {
   int endX=x+dx*distance,endZ=z+dz*distance;
   Cell endCell=cell(level,endX,endZ,start,end,cells,bellExemption);
   // Unknown terrain makes the whole candidate span unsafe. Known but non-paveable
   // terrain can be an interior gorge floor, so continue scanning for the far bank.
   if(!endCell.known())return null;
   if(!endCell.passable())continue;
   if(endCell.y()<startColumn.y()-1||Math.abs(endCell.y()-startColumn.y())>distance)continue;
   if(!gorgeCrossSection(level,endX,endZ,dx,dz,start,ownerBell,peerBell))continue;
   Map<Long,Integer> deckByPoint=new HashMap<>();int deepest=0;boolean valid=true;
   for(int step=1;step<distance&&valid;step++) {
    int px=x+dx*step,pz=z+dz*step;
    int deckY=interpolate(startColumn.y(),endCell.y(),step,distance);
    for(int side=-Roads.ROAD_HALF_WIDTH;side<=Roads.ROAD_HALF_WIDTH;side++) {
     int sx=px+(dz==0?0:side),sz=pz+(dx==0?0:side);
     Cell lane=cell(level,sx,sz,start,end,cells,bellExemption);
     // A deep bridge deck does not need the gorge floor to accept ordinary gravel paving;
     // the paid support plan below validates that load path independently. Keep ordinary,
     // low-clearance sections subject to the normal roadability test.
     if(!lane.known()||(!lane.passable()&&deckY-lane.y()<2)) {valid=false;break;}
     RoadClearing.Column clearing=RoadClearing.column(level,null,sx,sz,new HashMap<>(),"gorge:"+sx+":"+sz);
     if(clearing==null||clearing.next()!=null) {valid=false;break;}
     BlockPos ground=clearing.ground();BlockState floor=level.getBlockState(ground);
     if(!floor.getFluidState().isEmpty()||floor.hasBlockEntity()||floor.is(Blocks.FARMLAND)
       ||Roads.isProtectedLaneCell(level,ground)
       ||Roads.protectedBridgeCell(level,ground,ownerBell,peerBell)) {valid=false;break;}
     int delta=deckY-ground.getY();
     if(delta < -2||delta>MAX_GORGE_DEPTH) {valid=false;break;}
     if(delta<0&&!cuttable(floor)) {valid=false;break;}
     BlockPos deck=new BlockPos(sx,deckY,sz);
     if(delta>0) {
      if(!de.villagerplus.world.LoadedColumns.ready(level, deck)) {valid=false;break;}
      BlockState deckState=level.getBlockState(deck);
      if((!deckState.isAir()&&!deckState.is(Blocks.SPRUCE_PLANKS))||deckState.hasBlockEntity()
       ||!deckState.getFluidState().isEmpty()||!level.getBlockState(deck.above()).isAir()
       ||!level.getBlockState(deck.above(2)).isAir()) {valid=false;break;}
      if(delta>=2&&RoadBridge.plan(level,deck,ownerBell,peerBell)==null) {valid=false;break;}
     }
     deepest=Math.max(deepest,delta);
    }
    if(valid)deckByPoint.put(key(px,pz),deckY);
   }
   if(valid&&deepest>=3) {
    deckByPoint.put(key(x,z),startColumn.y());deckByPoint.put(key(endX,endZ),endCell.y());
    return new GorgeCrossing(endX,endZ,distance,Map.copyOf(deckByPoint));
   }
  }
  return null;
 }

 private static int interpolate(int fromY,int toY,int step,int length) {
  return fromY+(int)Math.round((toY-fromY)*(step/(double)length));
 }

 private static boolean gorgeCrossSection(ServerLevel level,int x,int z,int dx,int dz,BlockPos reference,
                                           BlockPos ownerBell,BlockPos peerBell) {
  int low=Integer.MAX_VALUE,high=Integer.MIN_VALUE;
  for(int side=-Roads.ROAD_HALF_WIDTH;side<=Roads.ROAD_HALF_WIDTH;side++) {
   int sx=x+(dz==0?0:side),sz=z+(dx==0?0:side);
   Column lane=column(level,sx,sz,reference);
   if(!lane.passable()||!lane.known())return false;
   if(Roads.protectedBridgeCell(level,new BlockPos(sx,lane.y(),sz),ownerBell,peerBell))return false;
   low=Math.min(low,lane.y());high=Math.max(high,lane.y());
  }
  return high-low<=2;
 }

 private static boolean cuttable(BlockState state) {
  return state.is(net.minecraft.tags.BlockTags.DIRT)||state.is(Blocks.GRASS_BLOCK)||state.is(Blocks.MYCELIUM)
   ||state.is(Blocks.PODZOL)||state.is(Blocks.COARSE_DIRT)||state.is(Blocks.SNOW_BLOCK)
   ||state.is(Blocks.SAND)||state.is(Blocks.RED_SAND)||state.is(Blocks.GRAVEL);
 }

 private static Cell cell(ServerLevel level,int x,int z,BlockPos start,BlockPos end,Map<Long,Cell> memo,boolean bellExemption) {
  long key=key(x,z);Cell cached=memo.get(key);if(cached!=null)return cached;
  int endpointDistance=Math.min(Math.abs(x-start.getX())+Math.abs(z-start.getZ()),Math.abs(x-end.getX())+Math.abs(z-end.getZ()));
  if(!de.villagerplus.world.LoadedColumns.ready(level, new BlockPos(x,start.getY(),z))) {Cell c=new Cell(true,0,false);memo.put(key,c);return c;}
  if(bellExemption&&endpointDistance<=8) {
   int y=de.villagerplus.world.LoadedColumns.heightOrMinY(level, Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z)-1;
   BlockPos bell=x==start.getX()&&z==start.getZ()?start:x==end.getX()&&z==end.getZ()?end:null;
   // The bell is a virtual route marker, not a lane to walk on or pave. A
   // floor-standing bell otherwise contributes an extra heightmap block and
   // turns a normal one-block podium step into an impassable two-block edge.
   if(bell!=null&&bell.getY()==y&&level.getBlockState(bell).is(Blocks.BELL)) {
    BlockPos floor=bell.below();
    BlockState support=level.getBlockState(floor);
    if(!support.hasBlockEntity()&&support.getFluidState().isEmpty()&&support.isFaceSturdy(level,floor,Direction.UP))y--;
   }
   Cell c=new Cell(true,y,true);memo.put(key,c);return c;
  }
  Column result=column(level,x,z,start);
  Cell cell=new Cell(result.passable(),result.y(),result.known());memo.put(key,cell);return cell;
 }

 private record Column(boolean passable,int y,boolean known) { }
 private static Column column(ServerLevel level,int x,int z,BlockPos reference) {
  BlockPos probe=new BlockPos(x,reference.getY(),z);if(!de.villagerplus.world.LoadedColumns.ready(level, probe))return new Column(true,0,false);
  Map<String,Long> scratch=new HashMap<>();RoadClearing.Column clearing=RoadClearing.column(level,null,x,z,scratch,"route");
  if(clearing==null)return new Column(false,0,true);
  BlockPos ground=clearing.ground();BlockState surface=level.getBlockState(ground);
  if(!surface.getFluidState().isEmpty())return new Column(RoadBridge.plan(level,ground)!=null,ground.getY(),true);
  if(clearing.next()==null) {
   if(surface.is(Blocks.GRAVEL)||surface.is(Blocks.COBBLESTONE)||surface.is(Blocks.SANDSTONE)
    ||surface.is(Blocks.SMOOTH_SANDSTONE)||surface.is(Blocks.SPRUCE_PLANKS))return new Column(true,ground.getY(),true);
   BlockState desired=Blocks.GRAVEL.defaultBlockState();
   if(!surface.is(desired.getBlock())&&!Roads.repairable(level,new Roads.Repair(ground,desired)))return new Column(false,ground.getY(),true);
  }
  return new Column(true,ground.getY(),true);
 }

 /** An access anchor must start the same full three-lane transition used by A*, not only a footpath. */
 static boolean anchorLink(ServerLevel level,BlockPos from,BlockPos to) {
  int dx=to.getX()-from.getX(),dz=to.getZ()-from.getZ();
  if(Math.abs(dx)+Math.abs(dz)!=1)return false;
  for(int side=-Roads.ROAD_HALF_WIDTH;side<=Roads.ROAD_HALF_WIDTH;side++) {
   if(!de.villagerplus.world.LoadedColumns.ready(level,from.offset(dz*side,0,dx*side))
    ||!de.villagerplus.world.LoadedColumns.ready(level,to.offset(dz*side,0,dx*side)))return false;
  }
  Map<Long,Cell> memo=new HashMap<>();
  Cell a=cell(level,from.getX(),from.getZ(),from,to,memo,false);
  Cell b=cell(level,to.getX(),to.getZ(),from,to,memo,false);
  return a.known()&&b.known()&&a.passable()&&b.passable()&&a.y()==from.getY()-1&&b.y()==to.getY()-1
   &&Math.abs(a.y()-b.y())<=1
   &&crossSection(level,from.getX(),from.getZ(),dx,dz,from,to,memo,false)
   &&crossSection(level,to.getX(),to.getZ(),dx,dz,from,to,memo,false);
 }

 private static boolean crossSection(ServerLevel level,int x,int z,int dx,int dz,BlockPos start,BlockPos end,Map<Long,Cell> memo,boolean bellExemption) {
  int px=dz, pz=dx;int min=Integer.MAX_VALUE,max=Integer.MIN_VALUE;
  for(int side=-Roads.ROAD_HALF_WIDTH;side<=Roads.ROAD_HALF_WIDTH;side++) {
   int sx=x+px*side,sz=z+pz*side;
   int endpointDistance=Math.min(Math.abs(sx-start.getX())+Math.abs(sz-start.getZ()),Math.abs(sx-end.getX())+Math.abs(sz-end.getZ()));
   if(bellExemption&&endpointDistance<=8)continue;
   Cell c=cell(level,sx,sz,start,end,memo,bellExemption);if(!c.passable())return false;if(!c.known())continue;
   min=Math.min(min,c.y());max=Math.max(max,c.y());
  }
  // The physical builder can safely cut/fill up to two blocks to level a three-lane section.
  return min==Integer.MAX_VALUE||max-min<=2;
 }

 /** A Manhattan lower bound also holds when one safe bridge edge spans several columns. */
 static boolean withinDetourBudget(int travelled,int remaining,int baseline) {
  return travelled+remaining<=baseline+MAX_EXTRA;
 }

 private static int heuristic(int x,int z,int tx,int tz){return Math.abs(tx-x)+Math.abs(tz-z);}
 private static long key(int x,int z){return new BlockPos(x,0,z).asLong();}
}
