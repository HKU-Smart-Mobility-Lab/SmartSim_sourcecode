# Hong Kong basemap sources

`hksar_land_1to200k.geojson` is the land-area-fill (`ELEVPOLY`, `CLASS=BAT`,
`TYPE=LAF`) layer from the Survey and Mapping Office, Lands Department, HKSAR
Government 1:200,000 topographic dataset. It was downloaded in WGS84
(`EPSG:4326`) through the CSDI WFS service on 2026-07-29.

- Dataset page: https://data.gov.hk/en-data/dataset/hk-landsd-openmap-b200k-topographic-map-of-hong-kong/resource/76e40dd7-4390-4564-a4a7-92a45a679df5
- WFS endpoint: https://portal.csdi.gov.hk/server/services/common/landsd_rcd_1637221403405_18403/MapServer/WFSServer?service=WFS&version=2.0.0&request=GetFeature&typeNames=ELEVPOLY&outputFormat=GeoJSON&srsName=EPSG:4326&count=10000
- Terms: https://portal.csdi.gov.hk/csdi-webpage/doc/TNC

`hksar_18_district_boundary.json` is the Home Affairs Department's WGS84
18-district boundary dataset. It is retained as an optional administrative
outline, not as a land fill because district jurisdictions include sea areas.

- Dataset page: https://data.gov.hk/en-data/dataset/hk-had-json1-hong-kong-administrative-boundaries/resource/c3810fd6-7b47-40f8-91bc-3e5bc9618cc8
