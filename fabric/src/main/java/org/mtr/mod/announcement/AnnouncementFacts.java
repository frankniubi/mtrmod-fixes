package org.mtr.mod.announcement;

import org.mtr.core.data.Data;
import org.mtr.core.data.Route;
import org.mtr.core.data.RoutePlatformData;
import org.mtr.core.data.Station;
import org.mtr.libraries.it.unimi.dsi.fastutil.ints.IntAVLTreeSet;
import org.mtr.mod.data.InterchangeRouteDisplay;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * Everything that can be announced about the next stop of a vehicle, and the names under which templates refer to it.
 */
public final class AnnouncementFacts {

	private static final String STATION = "站名";
	private static final String ROUTE = "线路";
	private static final String DESTINATION = "终点";
	private static final String INTERCHANGE = "换乘";
	private static final String NEARBY_STATION = "附近车站";
	private static final String NEARBY_INTERCHANGE = "附近换乘";
	private static final String THROUGH_ROUTE = "直通线路";
	private static final String THROUGH_DESTINATION = "直通终点";
	private static final String ENGLISH_SUFFIX = "英文";
	private static final String RAILWAY = "铁路|railway services";
	private static final String AIRPORT = "航班|flights";

	/**
	 * The names that templates can use.
	 */
	public static final Collection<String> NAMES;

	static {
		final Collection<String> names = new LinkedHashSet<>();
		for (final String name : Arrays.asList(STATION, INTERCHANGE, DESTINATION, ROUTE, NEARBY_STATION, NEARBY_INTERCHANGE, THROUGH_ROUTE, THROUGH_DESTINATION)) {
			names.add(name);
			names.add(name + ENGLISH_SUFFIX);
		}
		NAMES = Collections.unmodifiableCollection(names);
	}

	public final String station;
	public final String route;
	public final String destination;
	public final boolean isTerminus;
	public final List<Line> interchanges;
	public final List<NearbyStation> nearbyStations;
	/**
	 * Empty unless the vehicle continues as another route after the next stop.
	 */
	public final String throughRoute;
	public final String throughDestination;
	public final int throughColor;

	public AnnouncementFacts(String station, String route, String destination, boolean isTerminus, List<Line> interchanges, List<NearbyStation> nearbyStations, String throughRoute, String throughDestination, int throughColor) {
		this.station = station;
		this.route = route;
		this.destination = destination;
		this.isTerminus = isTerminus;
		this.interchanges = interchanges;
		this.nearbyStations = nearbyStations;
		this.throughRoute = throughRoute;
		this.throughDestination = throughDestination;
		this.throughColor = throughColor;
	}

	/**
	 * @param throughRouteId the route the vehicle runs next, or 0
	 * @param platformId     the platform of the next stop
	 * @return {@code null} if the stop does not exist
	 */
	@Nullable
	public static AnnouncementFacts read(Data data, long routeId, long throughRouteId, long stationId, long platformId) {
		final Station station = data.stationIdMap.get(stationId);
		final Route route = data.routeIdMap.get(routeId);
		if (station == null || station.getName().isEmpty()) {
			return null;
		}

		final Route throughRoute = data.routeIdMap.get(throughRouteId);
		final boolean isThrough = throughRoute != null && !throughRoute.getName().isEmpty() && (route == null || route.getColor() != throughRoute.getColor() || !routeName(route).equals(routeName(throughRoute)));

		final IntAVLTreeSet excludedRouteColors = new IntAVLTreeSet();
		if (route != null) {
			excludedRouteColors.add(InterchangeRouteDisplay.normalizeColor(route.getColor()));
		}
		if (isThrough) {
			excludedRouteColors.add(InterchangeRouteDisplay.normalizeColor(throughRoute.getColor()));
		}

		final List<Line> interchanges = new ArrayList<>();
		final List<NearbyStation> nearbyStations = new ArrayList<>();
		InterchangeRouteDisplay.deduplicateForBroadcast(InterchangeRouteDisplay.getStationGroups(station, excludedRouteColors), stationId).forEach(stationGroup -> {
			final List<Line> lines = new ArrayList<>();
			stationGroup.getEntries().forEach(entry -> {
				final String spokenName;
				switch (entry.getCategory()) {
					case RAILWAY:
						spokenName = RAILWAY;
						break;
					case AIRPORT:
						spokenName = AIRPORT;
						break;
					default:
						spokenName = entry.getText();
						break;
				}
				lines.add(new Line(entry.getText(), spokenName, entry.getColor()));
			});
			if (stationGroup.getStationId() == stationId) {
				interchanges.addAll(lines);
			} else {
				nearbyStations.add(new NearbyStation(stationGroup.getStationName(), lines));
			}
		});

		return new AnnouncementFacts(
				station.getName(),
				route == null ? "" : routeName(route),
				route == null ? "" : destination(route, platformId),
				!isThrough && route != null && route.getCircularState() == Route.CircularState.NONE && isLastStop(route, platformId),
				interchanges,
				nearbyStations,
				isThrough ? routeName(throughRoute) : "",
				isThrough ? destination(throughRoute, 0) : "",
				isThrough ? throughRoute.getColor() : 0
		);
	}

	public AnnouncementFacts withTerminus(boolean isTerminus) {
		return new AnnouncementFacts(station, route, destination, isTerminus, interchanges, nearbyStations, throughRoute, throughDestination, throughColor);
	}

	/**
	 * @param maxLines how many lines to list at most
	 */
	public Map<String, String> getSpokenValues(int maxLines) {
		final List<String> nearbyStationNames = new ArrayList<>();
		final List<Line> nearbyLines = new ArrayList<>();
		nearbyStations.forEach(nearbyStation -> {
			nearbyStationNames.add(nearbyStation.name);
			nearbyLines.addAll(nearbyStation.lines);
		});

		final Map<String, String> values = getRouteValues();
		put(values, INTERCHANGE, spokenNames(interchanges), maxLines);
		put(values, NEARBY_STATION, nearbyStationNames, maxLines);
		put(values, NEARBY_INTERCHANGE, spokenNames(nearbyLines), maxLines);
		return values;
	}

	/**
	 * @return the messages to show, one after another
	 */
	public List<Message> getMessages(AnnouncementSettings.Chat templates) {
		final List<Message> messages = new ArrayList<>();
		final Map<String, String> values = getRouteValues();
		addMessage(messages, isTerminus && !templates.terminus.isEmpty() ? templates.terminus : templates.next, values, null);
		interchanges.forEach(line -> addMessage(messages, templates.interchange, lineValues(values, line), line.color));
		nearbyStations.forEach(nearbyStation -> {
			final Map<String, String> nearbyValues = new LinkedHashMap<>(values);
			put(nearbyValues, NEARBY_STATION, Collections.singletonList(nearbyStation.name), 1);
			addMessage(messages, templates.nearby, nearbyValues, null);
			nearbyStation.lines.forEach(line -> addMessage(messages, templates.interchange, lineValues(nearbyValues, line), line.color));
		});
		if (!throughRoute.isEmpty()) {
			addMessage(messages, templates.through, values, throughColor);
		}
		return messages;
	}

	private Map<String, String> getRouteValues() {
		final Map<String, String> values = new LinkedHashMap<>();
		put(values, STATION, Collections.singletonList(station), 1);
		put(values, ROUTE, Collections.singletonList(route), 1);
		put(values, DESTINATION, Collections.singletonList(destination), 1);
		put(values, THROUGH_ROUTE, Collections.singletonList(throughRoute), 1);
		put(values, THROUGH_DESTINATION, Collections.singletonList(throughDestination), 1);
		return values;
	}

	private static Map<String, String> lineValues(Map<String, String> values, Line line) {
		final Map<String, String> lineValues = new LinkedHashMap<>(values);
		put(lineValues, INTERCHANGE, Collections.singletonList(line.name), 1);
		return lineValues;
	}

	private static void addMessage(List<Message> messages, String template, Map<String, String> values, @Nullable Integer color) {
		final String text = AnnouncementTemplate.render(template, values);
		if (!text.isEmpty()) {
			messages.add(new Message(text, color));
		}
	}

	private static List<String> spokenNames(List<Line> lines) {
		final List<String> names = new ArrayList<>();
		lines.forEach(line -> names.add(line.spokenName));
		return names;
	}

	private static void put(Map<String, String> values, String name, List<String> items, int maxItems) {
		final Collection<String> chinese = new LinkedHashSet<>();
		final Collection<String> english = new LinkedHashSet<>();
		items.forEach(item -> {
			chinese.add(AnnouncementNames.chinese(item));
			english.add(AnnouncementNames.english(item));
		});
		values.put(name, join(chinese, maxItems, "、", "、"));
		values.put(name + ENGLISH_SUFFIX, join(english, maxItems, ", ", " and "));
	}

	private static String join(Collection<String> items, int maxItems, String separator, String lastSeparator) {
		final List<String> shownItems = new ArrayList<>();
		items.forEach(item -> {
			if (!item.isEmpty() && shownItems.size() < maxItems) {
				shownItems.add(item);
			}
		});
		final StringBuilder stringBuilder = new StringBuilder();
		for (int i = 0; i < shownItems.size(); i++) {
			if (i > 0) {
				stringBuilder.append(i == shownItems.size() - 1 ? lastSeparator : separator);
			}
			stringBuilder.append(shownItems.get(i));
		}
		return stringBuilder.toString();
	}

	private static String routeName(Route route) {
		return route.getName().split("\\|\\|")[0];
	}

	private static String destination(Route route, long platformId) {
		final List<RoutePlatformData> routePlatforms = route.getRoutePlatforms();
		int stopIndex = routePlatforms.size() - 1;
		for (int i = 0; i < routePlatforms.size(); i++) {
			if (routePlatforms.get(i).platform != null && routePlatforms.get(i).platform.getId() == platformId) {
				stopIndex = i;
				break;
			}
		}
		return stopIndex < 0 ? "" : route.getDestination(stopIndex);
	}

	private static boolean isLastStop(Route route, long platformId) {
		final List<RoutePlatformData> routePlatforms = route.getRoutePlatforms();
		final RoutePlatformData lastStop = routePlatforms.isEmpty() ? null : routePlatforms.get(routePlatforms.size() - 1);
		return lastStop != null && lastStop.platform != null && lastStop.platform.getId() == platformId;
	}

	public static final class Line {

		public final String name;
		public final String spokenName;
		public final int color;

		public Line(String name, String spokenName, int color) {
			this.name = name;
			this.spokenName = spokenName;
			this.color = color;
		}
	}

	public static final class NearbyStation {

		public final String name;
		public final List<Line> lines;

		public NearbyStation(String name, List<Line> lines) {
			this.name = name;
			this.lines = lines;
		}
	}

	public static final class Message {

		public final String text;
		/**
		 * The colour of the line this message is about, if any.
		 */
		@Nullable
		public final Integer color;

		public Message(String text, @Nullable Integer color) {
			this.text = text;
			this.color = color;
		}
	}
}
