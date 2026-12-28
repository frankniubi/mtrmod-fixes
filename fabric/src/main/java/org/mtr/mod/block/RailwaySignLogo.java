package org.mtr.mod.block;

import org.mtr.mapping.holder.Identifier;
import org.mtr.mod.Init;

import javax.annotation.Nullable;

/**
 * The operator logo next to the station name on a Railway Sign. It is chosen for each station slot and stored in that slot's text.
 */
public enum RailwaySignLogo {

	MTR("", "MTR", "station"),
	FRANK_RAIL("frank_rail", "Frank Rail", "logo_frank_rail"),
	LIYV_RAIL("liyv_rail", "Liyv Rail", "logo_liyv_rail"),
	IVEN_RAIL("iven_rail", "Iven Rail", "logo_iven_rail");

	/**
	 * Empty for the default logo, so signs saved before logos existed keep it.
	 */
	public final String id;
	public final String displayName;
	private final String textureName;

	RailwaySignLogo(String id, String displayName, String textureName) {
		this.id = id;
		this.displayName = displayName;
		this.textureName = textureName;
	}

	public Identifier getTexture() {
		return new Identifier(Init.MOD_ID, "textures/block/sign/" + textureName + ".png");
	}

	public static RailwaySignLogo fromId(@Nullable String id) {
		for (final RailwaySignLogo logo : values()) {
			if (logo.id.equals(id)) {
				return logo;
			}
		}
		return MTR;
	}
}
