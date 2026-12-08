package adris.altoclef.multiversion.entity;

//#if MC >= 12100
import adris.altoclef.mixins.PortalManagerAccessor;
import net.minecraft.block.NetherPortalBlock;
import net.minecraft.world.dimension.NetherPortal;
//#endif
import net.minecraft.entity.Entity;
import net.minecraft.util.math.Vec3d;
import net.minecraft.util.math.ChunkPos;

public class EntityHelper {

    //#if MC >= 12100
    public static boolean isInNetherPortal(Entity entity) {
        if (entity.getPortalCooldown() > 0) {
            return true;
        }
        if (entity.portalManager == null || !entity.portalManager.isInPortal()) {
            return false;
        }
        if (entity.portalManager instanceof PortalManagerAccessor acc) {
            return acc.accessPortal() instanceof NetherPortalBlock;
        }
        // Headless fallback (no Fabric Mixins): check if standing in a Nether Portal block
        var w = adris.altoclef.headless.BotClientBridge.world();
        return w != null && w.getBlockState(entity.getBlockPos()).getBlock() instanceof NetherPortalBlock;
    }
    //#endif

    //#if MC <= 11605
    //$$ public static Vec3d getEyePos(Entity entity) {
    //$$     return new Vec3d(entity.getX(), entity.getEyeY(), entity.getZ());
    //$$ }
    //$$
    //$$ public static ChunkPos getChunkPos(Entity entity) {
    //$$    return new ChunkPos(entity.getBlockPos());
    //$$ }
    //$$
    //$$ public static int getBlockX(Entity entity) {
    //$$      return entity.getBlockPos().getX();
    //$$  }
    //$$
    //$$ public static int getBlockY(Entity entity) {
    //$$      return entity.getBlockPos().getY();
    //$$  }
    //$$
    //$$ public static int getBlockZ(Entity entity) {
    //$$      return entity.getBlockPos().getZ();
    //$$  }
    //#endif

}
