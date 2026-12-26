package com.bedwarsqol.rewind.watch;

import net.minecraft.init.Blocks;
import net.minecraft.tileentity.TileEntityChest;
import net.minecraft.util.BlockPos;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class SeekTerrainTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @BeforeClass
    public static void vanilla() {
        HeadlessGame.bootstrap();
    }

    /** A chunk packet brings the chest's block only; vanilla's section builder asks the next tick for the rest. */
    @Test
    public void aChestThatWaitsForATickIsMadeWhilePaused() throws Exception {
        try (HeadlessGame g = new HeadlessGame()) {
            LoadedRecording r = SyntheticGame.write(tmp.newFolder(), 1);
            g.open(r);
            g.seek(r.timeline().startTick() + 20);
            BlockPos at = new BlockPos(3, 200, 5);
            Chunk chunk = g.mc.theWorld.getChunkFromBlockCoords(at);
            ExtendedBlockStorage section = new ExtendedBlockStorage(192, true);
            section.set(3, 8, 5, Blocks.chest.getDefaultState());
            chunk.getBlockStorageArray()[12] = section;

            assertNull(chunk.getTileEntity(at, Chunk.EnumCreateEntityType.QUEUED)); // as RegionRenderCache asks
            assertNull(chunk.getTileEntity(at, Chunk.EnumCreateEntityType.CHECK));
            SeekTerrain.blockEntities(g.mc.theWorld, at.getX(), at.getZ(), 1);
            assertTrue(chunk.getTileEntity(at, Chunk.EnumCreateEntityType.CHECK) instanceof TileEntityChest);
        }
    }
}
