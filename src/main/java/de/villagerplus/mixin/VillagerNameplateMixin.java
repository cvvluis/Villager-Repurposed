package de.villagerplus.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import de.villagerplus.village.Names;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.npc.villager.Villager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import java.util.LinkedHashMap;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Compact two-line village nameplate, depth-tested and limited to 24 blocks. */
@Mixin(EntityRenderer.class)
public abstract class VillagerNameplateMixin {
 @Shadow public abstract Font getFont();

 // Render-thread, value-keyed caches: no villager, entity ID, or render state is retained.
 // Cached components are published to render state and are never mutated afterward.
 @Unique private static final int villagerplus$MAX_PLATE_NAMES=128;
 @Unique private static final int villagerplus$MAX_PLATE_ROLES=32;
 @Unique private static final LinkedHashMap<String,Component> villagerplus$plateNames=new LinkedHashMap<>();
 @Unique private static final LinkedHashMap<String,Component[]> villagerplus$plateRoles=new LinkedHashMap<>();
 @Unique private static final Component[] villagerplus$apprenticePlates=new Component[10];
 @Unique private static final String[] villagerplus$plateStars={"★","★★","★★★","★★★★","★★★★★"};

 @Unique private static Component villagerplus$plateName(String renderedName) {
  Component name=villagerplus$plateNames.get(renderedName);
  if(name!=null)return name;
  name=Component.literal("  "+renderedName+"  ").withColor(0xFFE8AF);
  if(villagerplus$plateNames.size()>=villagerplus$MAX_PLATE_NAMES)villagerplus$plateNames.pollFirstEntry();
  villagerplus$plateNames.put(renderedName,name);
  return name;
 }

 // A null role is apprentice, never confused with a datapack profession path.
 @Unique private static Component villagerplus$plateScore(String role,int level,boolean wounded) {
  Component[] row=role==null?villagerplus$apprenticePlates:villagerplus$plateRoles.get(role);
  if(row==null) {
   row=new Component[10];
   if(villagerplus$plateRoles.size()>=villagerplus$MAX_PLATE_ROLES)villagerplus$plateRoles.pollFirstEntry();
   villagerplus$plateRoles.put(role,row);
  }
  int stars=Math.max(1,Math.min(5,level))-1;
  int i=stars+(wounded?5:0);
  Component score=row[i];
  if(score==null) {
   // Leave translations as Components. Minecraft refreshes visual order on Language identity changes.
   Component profession=role==null?Component.translatable("gui.villagerplus.nameplate_apprentice"):Names.professionComponent(role);
   score=Component.translatable("gui.villagerplus.nameplate_level",profession,villagerplus$plateStars[stars])
    .withColor(wounded?0xF1A58A:0xBBD4B0);
   row[i]=score;
  }
  return score;
 }
 @Inject(method="extractRenderState",at=@At("RETURN"))
 private void vp$plate(Entity entity,EntityRenderState state,float partial,CallbackInfo ci) {
  if(!(entity instanceof Villager v) || !v.hasCustomName() || v.isInvisible() || state.distanceToCameraSq>576)return;
  state.nameTag=villagerplus$plateName(v.getCustomName().getString());
  var data=v.getVillagerData();
  String role=null;
  if(!v.isBaby()) {
   var key=data.profession().unwrapKey().orElse(null);
   role=key==null?"none":key.identifier().getPath();
  }
  state.scoreText=villagerplus$plateScore(role,data.level(),v.getHealth()<v.getMaxHealth()/2);
  if(state.nameTagAttachment==null)state.nameTagAttachment=new net.minecraft.world.phys.Vec3(0,v.getBbHeight()+.5,0);
 }
 @Inject(method="submitNameDisplay(Lnet/minecraft/client/renderer/entity/state/EntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V",at=@At("HEAD"),cancellable=true)
 private void vp$draw(EntityRenderState state,PoseStack pose,SubmitNodeCollector out,CameraRenderState camera,CallbackInfo ci) {
  if(state.entityType!=EntityTypes.VILLAGER || state.nameTag==null || state.scoreText==null || state.distanceToCameraSq>576 || state.nameTagAttachment==null)return;
  pose.pushPose();var at=state.nameTagAttachment;pose.translate(at.x,at.y+.15,at.z);pose.mulPose(camera.orientation);pose.scale(.0225F,-.0225F,.0225F);
  Font font=getFont();
  out.submitText(pose,-font.width(state.nameTag)/2F,-12,state.nameTag.getVisualOrderText(),false,Font.DisplayMode.NORMAL,state.lightCoords,0xFFFFE8AF,0xDE30271D,0);
  out.submitText(pose,-font.width(state.scoreText)/2F,0,state.scoreText.getVisualOrderText(),false,Font.DisplayMode.NORMAL,state.lightCoords,0xFFBBD4B0,0xDE30271D,0);
  pose.popPose();ci.cancel();
 }
}
