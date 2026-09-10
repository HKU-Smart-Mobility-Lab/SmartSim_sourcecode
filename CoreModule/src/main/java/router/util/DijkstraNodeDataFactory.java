/* *********************************************************************** *
 * project: org.matsim.*
 * DijkstraNodeDataFactory.java
 *                                                                         *
 * *********************************************************************** *
 *                                                                         *
 * copyright       : (C) 2011 by the members listed in the COPYING,        *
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

package router.util;

import org.matsim.core.router.util.DijkstraNodeData;
import org.matsim.core.router.util.NodeData;
import org.matsim.core.router.util.NodeDataFactory;

public class DijkstraNodeDataFactory implements NodeDataFactory {

	@Override
	public NodeData createNodeData() {
		return new DijkstraNodeData();
	}
}