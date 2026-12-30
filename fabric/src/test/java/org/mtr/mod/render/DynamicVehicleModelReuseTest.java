package org.mtr.mod.render;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mtr.core.serializer.JsonReader;
import org.mtr.core.tool.Utilities;
import org.mtr.libraries.it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import org.mtr.libraries.it.unimi.dsi.fastutil.objects.ObjectArrayList;
import org.mtr.mapping.holder.Box;
import org.mtr.mapping.holder.Identifier;
import org.mtr.mod.resource.BlockbenchModel;
import org.mtr.mod.resource.ModelProperties;
import org.mtr.mod.resource.OptimizedModelWrapper;
import org.mtr.mod.resource.PartCondition;
import org.mtr.mod.resource.PositionDefinitions;

public final class DynamicVehicleModelReuseTest {

	private static final String MINIMAL_BBMODEL = "{"
			+ "\"resolution\":{\"width\":16,\"height\":16},"
			+ "\"elements\":["
			+ "  {\"name\":\"body_cube\",\"from\":[-8,0,-8],\"to\":[8,16,8],\"origin\":[0,0,0],\"rotation\":[0,0,0],\"uv_offset\":[0,0],\"uuid\":\"u-body\"},"
			+ "  {\"name\":\"floor_cube\",\"from\":[-8,0,-8],\"to\":[8,1,8],\"origin\":[0,0,0],\"rotation\":[0,0,0],\"uv_offset\":[0,0],\"uuid\":\"u-floor\"},"
			+ "  {\"name\":\"doorway_cube\",\"from\":[-10,0,-4],\"to\":[-8,2,4],\"origin\":[0,0,0],\"rotation\":[0,0,0],\"uv_offset\":[0,0],\"uuid\":\"u-doorway\"}"
			+ "],"
			+ "\"groups\":["
			+ "  {\"name\":\"body\",\"origin\":[0,0,0],\"rotation\":[0,0,0],\"uuid\":\"g-body\",\"children\":[\"u-body\"]},"
			+ "  {\"name\":\"floor\",\"origin\":[0,0,0],\"rotation\":[0,0,0],\"uuid\":\"g-floor\",\"children\":[\"u-floor\"]},"
			+ "  {\"name\":\"doorway\",\"origin\":[0,0,0],\"rotation\":[0,0,0],\"uuid\":\"g-doorway\",\"children\":[\"u-doorway\"]}"
			+ "]"
			+ "}";

	private static final String MINIMAL_PROPERTIES = "{"
			+ "\"modelYOffset\":1,"
			+ "\"parts\":["
			+ "  {\"names\":[\"body\"],\"positionDefinitions\":[\"center\"],\"condition\":\"NORMAL\",\"renderStage\":\"EXTERIOR\",\"type\":\"NORMAL\"},"
			+ "  {\"names\":[\"floor\"],\"positionDefinitions\":[\"center\"],\"condition\":\"NORMAL\",\"renderStage\":\"EXTERIOR\",\"type\":\"FLOOR\"},"
			+ "  {\"names\":[\"doorway\"],\"positionDefinitions\":[\"center\"],\"condition\":\"NORMAL\",\"renderStage\":\"EXTERIOR\",\"type\":\"DOORWAY\"}"
			+ "]"
			+ "}";

	private static final String MINIMAL_POSITIONS = "{"
			+ "\"positionDefinitions\":["
			+ "  {\"name\":\"center\",\"positions\":[{\"x\":0,\"y\":0,\"z\":0}],\"positionsFlipped\":[]}"
			+ "]"
			+ "}";

	@Test
	public void writeFloorsAndDoorwaysPreservesGeometryAcrossRepeatedBuilds() {
		final DynamicVehicleModel model = new DynamicVehicleModel(
				new BlockbenchModel(new JsonReader(Utilities.parseJson(MINIMAL_BBMODEL))),
				new Identifier("mtr", "textures/block/white.png"),
				new ModelProperties(new JsonReader(Utilities.parseJson(MINIMAL_PROPERTIES))),
				new PositionDefinitions(new JsonReader(Utilities.parseJson(MINIMAL_POSITIONS))),
				"test_car"
		);

		for (int pass = 1; pass <= 3; pass++) {
			final ObjectArrayList<Box> floors = new ObjectArrayList<>();
			final ObjectArrayList<Box> doorways = new ObjectArrayList<>();
			final ObjectArrayList<Box> weatherCovers = new ObjectArrayList<>();
			final Object2ObjectOpenHashMap<PartCondition, ObjectArrayList<OptimizedModelWrapper.MaterialGroupWrapper>> matOpen = new Object2ObjectOpenHashMap<>();
			final Object2ObjectOpenHashMap<PartCondition, ObjectArrayList<OptimizedModelWrapper.MaterialGroupWrapper>> matClosed = new Object2ObjectOpenHashMap<>();
			final Object2ObjectOpenHashMap<PartCondition, ObjectArrayList<OptimizedModelWrapper.ObjModelWrapper>> objOpen = new Object2ObjectOpenHashMap<>();
			final Object2ObjectOpenHashMap<PartCondition, ObjectArrayList<OptimizedModelWrapper.ObjModelWrapper>> objClosed = new Object2ObjectOpenHashMap<>();

			model.writeFloorsAndDoorways(floors, doorways, weatherCovers, matOpen, matClosed, objOpen, objClosed);

			Assertions.assertFalse(model.isModelGeometryConsumed(), "Pass " + pass + ": geometry must remain reusable");
			Assertions.assertEquals(1, floors.size(), "Pass " + pass + ": floors missing");
			Assertions.assertEquals(1, doorways.size(), "Pass " + pass + ": doorways missing");
			Assertions.assertNotNull(matOpen.get(PartCondition.NORMAL), "Pass " + pass + ": open-door body material groups missing");
			Assertions.assertFalse(matOpen.get(PartCondition.NORMAL).isEmpty(), "Pass " + pass + ": open-door body material groups empty");
			Assertions.assertNotNull(matClosed.get(PartCondition.NORMAL), "Pass " + pass + ": closed-door body material groups missing");
			Assertions.assertFalse(matClosed.get(PartCondition.NORMAL).isEmpty(), "Pass " + pass + ": closed-door body material groups empty");
		}
	}
}
