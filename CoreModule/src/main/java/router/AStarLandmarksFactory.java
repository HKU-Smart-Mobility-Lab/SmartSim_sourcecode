/* *********************************************************************** *
 * project: org.matsim.*
 * AStarLandmarksFactory
 *                                                                         *
 * *********************************************************************** *
 *                                                                         *
 * copyright       : (C) 2009 by the members listed in the COPYING,        *
 *                   LICENSE and WARRANTY file.                            *
 * email           : info at matsim dot org                                *
 *                                                                         *
 * *********************************************************************** *
 *                                                                         *
 *   This program is free software; you can redistribute it and/or modify  *
 *   it under the terms of the GNU General Public License as published by  *
 *   the Free Software Foundation; either version 2 of the License, or     *
 *   (at your option) any later version.                                   *
 *   See also COPYING, LICENSE and WARRANTY file                           *
 *                                                                         *
 * *********************************************************************** */

package router;

import java.util.HashMap;
import java.util.Map;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import lombok.Setter;
import org.matsim.api.core.v01.network.Network;
import org.matsim.core.config.groups.GlobalConfigGroup;
import router.util.LeastCostPathCalculator;
import router.util.LeastCostPathCalculatorFactory;
import router.util.PreProcessLandmarks;
import router.util.TravelDisutility;
import router.util.TravelTime;

/**
 * @author dgrether
 */
@Singleton
@Setter
public class AStarLandmarksFactory implements LeastCostPathCalculatorFactory {

	public Map<Network, PreProcessLandmarks> preProcessData = new HashMap<>();

	private final int nThreads;

	@Inject
	public AStarLandmarksFactory(final GlobalConfigGroup globalConfigGroup) {
		this(globalConfigGroup.getNumberOfThreads());
	}

	public AStarLandmarksFactory(int numberOfThreads) {
		this.nThreads = numberOfThreads;
	}

	@Override
	public synchronized LeastCostPathCalculator createPathCalculator(final Network network, final TravelDisutility travelCosts, final TravelTime travelTimes) {
		PreProcessLandmarks preProcessLandmarks = this.preProcessData.get(network);
		if (preProcessLandmarks == null) {
			System.out.println("111111111111111111111");
			preProcessLandmarks = new PreProcessLandmarks(travelCosts);
			preProcessLandmarks.setNumberOfThreads(nThreads);
			preProcessLandmarks.run(network);
			this.preProcessData.put(network, preProcessLandmarks);
		}

		final double overdoFactor = 10;
		return new AStarLandmarks(network, preProcessLandmarks, travelCosts, travelTimes, overdoFactor);
	}
}
