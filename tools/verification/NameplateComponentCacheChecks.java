package de.villagerplus.mixin;

import de.villagerplus.village.Names;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.client.resources.language.ClientLanguage;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;

/** Standalone client text parity test, not a graphics launch or frame-rate measurement. */
public final class NameplateComponentCacheChecks {
 private record Glyph(int index,Style style,int codepoint) { }
 private static final String APPRENTICE="gui.villagerplus.nameplate_apprentice";
 private static final String LEVEL="gui.villagerplus.nameplate_level";
 private static final String FARMER="gui.villagerplus.profession_farmer";
 private NameplateComponentCacheChecks() {}

 private static Method method(String name,Class<?>... args)throws ReflectiveOperationException {
  var method=VillagerNameplateMixin.class.getDeclaredMethod(name,args);
  method.setAccessible(true);
  return method;
 }
 private static List<Glyph> visual(Component text) {
  List<Glyph> out=new ArrayList<>();
  text.getVisualOrderText().accept((index,style,codepoint)->{
   out.add(new Glyph(index,style,codepoint));
   return true;
  });
  return out;
 }
 private static Component legacyName(String renderedName) {
  return Component.literal("  "+renderedName+"  ").withColor(0xFFE8AF);
 }
 private static Component legacyScore(String role,int level,boolean wounded) {
  var profession=role==null?Component.translatable(APPRENTICE):Names.professionComponent(role);
  return Component.translatable(LEVEL,profession,"★".repeat(Math.max(1,Math.min(5,level))))
   .withColor(wounded?0xF1A58A:0xBBD4B0);
 }
 private static Component name(Method method,String renderedName)throws ReflectiveOperationException {
  return (Component) method.invoke(null,renderedName);
 }
 private static Component score(Method method,String role,int level,boolean wounded)throws ReflectiveOperationException {
  return (Component) method.invoke(null,role,level,wounded);
 }
 private static void check(boolean pass,String what) {
  if(!pass)throw new AssertionError(what);
 }
 private static void parity(Component cached,Component old) {
  check(cached.equals(old),"exact component contents/style");
  check(cached.getString().equals(old.getString()),"resolved text");
  check(visual(cached).equals(visual(old)),"ordered glyph code point, style, index");
 }
 private static int keys(String fieldName)throws ReflectiveOperationException {
  var field=VillagerNameplateMixin.class.getDeclaredField(fieldName);
  field.setAccessible(true);
  return ((Map<?,?>)field.get(null)).size();
 }
 public static void main(String[] args)throws ReflectiveOperationException {
  Method names=method("villagerplus$plateName",String.class);
  Method scores=method("villagerplus$plateScore",String.class,int.class,boolean.class);
  var ctor=ClientLanguage.class.getDeclaredConstructor(Map.class,boolean.class);
  ctor.setAccessible(true);
  Language original=Language.getInstance();
  try {
   Language.inject(ctor.newInstance(Map.of(APPRENTICE,"Apprentice",LEVEL,"%1$s %2$s",FARMER,"Farmer"),false));
   Component farmer=score(scores,"farmer",3,true);
   Component apprentice=score(scores,null,0,false);
   var oldVisual=apprentice.getVisualOrderText();
   check(apprentice.getString().equals("Apprentice ★"),"initial apprentice localization");
   check(apprentice==score(scores,null,1,false),"low level clamp uses same row");
   check(score(scores,"farmer",5,false)==score(scores,"farmer",100,false),"high level clamp uses same row");
   check(farmer!=score(scores,"farmer",3,false),"injury flips the score style");
   check(apprentice!=score(scores,"apprentice",1,false),"registered/custom role named apprentice stays distinct");

   Language.inject(ctor.newInstance(Map.of(APPRENTICE,"متدرب",LEVEL,"%2$s: %1$s",FARMER,"مزارع"),true));
   check(apprentice==score(scores,null,1,false),"same apprentice Component survived language swap");
   check(apprentice.getVisualOrderText()!=oldVisual,"Minecraft invalidates old bidi sequence");
   check(apprentice.getString().equals("★: متدرب"),"locale swap resolves apprentice and translated ordering");
   parity(apprentice,legacyScore(null,0,false));
   parity(farmer,legacyScore("farmer",3,true));
   for(String role:new String[]{null,"none","farmer","apprentice","clock_maker",""}) {
    for(int level:new int[]{0,1,2,3,4,5,8}) {
     for(boolean wounded:new boolean[]{false,true})parity(score(scores,role,level,wounded),legacyScore(role,level,wounded));
    }
   }
   for(String name:new String[]{"","Wilma","Greta","عبدالله Alex","⌛"})parity(name(names,name),legacyName(name));
   Component first=name(names,"Fixed Name"), second=name(names,"Updated Name");
   for(int i=0;i<20_000;i++) {
    check(name(names,"Fixed Name")==first && name(names,"Updated Name")==second,"bounded cache hit reuses both live text values");
    check(score(scores,"farmer",3,true)==farmer && score(scores,null,1,false)==apprentice,"steady roles reused");
   }
   check(first!=second,"name change selects independent immutable-by-convention value");

   for(int i=0;i<160;i++)parity(name(names,"name "+i),legacyName("name "+i));
   for(int i=0;i<64;i++)parity(score(scores,"role_"+i,3,true),legacyScore("role_"+i,3,true));
   check(keys("villagerplus$plateNames")==128 && keys("villagerplus$plateRoles")==32,"both caches hard capped");
   check(name(names,"Fixed Name")!=first && score(scores,"farmer",3,true)!=farmer,"evicted values safely recreated");
   parity(name(names,"Fixed Name"),legacyName("Fixed Name"));
   parity(score(scores,"farmer",3,true),legacyScore("farmer",3,true));
  } finally { Language.inject(original); }
  System.out.println("PASS: exact nameplate Components and real Minecraft RTL glyph order, translated apprentice language swap, clamped level/injury, 20,000 alternating name/role lookups, capped caches and eviction.");
 }
}
