import { useAppSelector } from '../state/store';

/**
 * Legend for zones and asset symbols. Zone names are shown here (and in
 * popups) because the map uses an empty style with no locally-bundled glyphs,
 * so no map text is rendered.
 */
export function Legend(): JSX.Element {
  const zones = useAppSelector((s) => s.ui.zones);

  return (
    <section className="legend" aria-label="Map legend">
      <h2 className="legend-title">Legend</h2>
      <ul className="legend-symbols">
        <li>
          <span className="legend-swatch restricted" aria-hidden="true" />
          <span className="legend-line-solid" aria-hidden="true" />
          Restricted (solid outline)
        </li>
        <li>
          <span className="legend-swatch advisory" aria-hidden="true" />
          <span className="legend-line-dashed" aria-hidden="true" />
          Advisory (dashed outline)
        </li>
        <li>
          <span className="legend-arrow" aria-hidden="true" />
          Asset (rotates by heading)
        </li>
      </ul>
      {zones.length > 0 && (
        <div className="legend-zones">
          <h3 className="legend-subtitle">Zones</h3>
          <ul className="zone-list">
            {zones.map((z) => (
              <li key={z.properties.zoneId}>
                <span className="zone-id">{z.properties.zoneId}</span>
                <span className="zone-name">{z.properties.name}</span>
                <span className={`zone-class ${z.properties.class.toLowerCase()}`}>
                  {z.properties.class}
                </span>
              </li>
            ))}
          </ul>
        </div>
      )}
    </section>
  );
}
