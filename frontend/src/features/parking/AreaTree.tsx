import Box from '@mui/material/Box';
import IconButton from '@mui/material/IconButton';
import List from '@mui/material/List';
import ListItem from '@mui/material/ListItem';
import ListItemButton from '@mui/material/ListItemButton';
import ListItemText from '@mui/material/ListItemText';
import { useState } from 'react';

import type { Schemas } from '../../api';
import { StatusChip } from '../../shared';

type ParkingArea = Schemas['ParkingArea'];

// The width of the open and close button, kept free beside an area without sub-areas.
const TOGGLE_SIZE = 40;

type AreaTreeProps = {
  areas: ParkingArea[];
  selected: string | null;
  onSelect: (code: string | null) => void;
};

export function AreaTree({ areas, selected, onSelect }: AreaTreeProps) {
  // Held here rather than per area, so a level stays closed while the one above it is closed.
  const [collapsed, setCollapsed] = useState<ReadonlySet<string>>(new Set());

  const toggle = (code: string) => {
    setCollapsed((current) => {
      const next = new Set(current);
      if (!next.delete(code)) {
        next.add(code);
      }
      return next;
    });
  };

  const renderArea = ({ code, name, active, open, children }: ParkingArea) => {
    const expanded = !collapsed.has(code);

    return (
      <ListItem key={code} disablePadding sx={{ display: 'block' }}>
        <Box sx={{ display: 'flex', alignItems: 'center' }}>
          {children.length > 0 ? (
            <IconButton
              aria-label={`Sub-areas of ${name}`}
              aria-expanded={expanded}
              onClick={() => toggle(code)}
              sx={{ width: TOGGLE_SIZE, height: TOGGLE_SIZE }}
            >
              <span aria-hidden="true">{expanded ? '▾' : '▸'}</span>
            </IconButton>
          ) : (
            <Box sx={{ width: TOGGLE_SIZE, flexShrink: 0 }} />
          )}
          <ListItemButton
            selected={selected === code}
            aria-current={selected === code ? 'true' : undefined}
            onClick={() => onSelect(code)}
            sx={{ gap: 1 }}
          >
            <ListItemText primary={name} />
            {!active && <StatusChip label="Closed" tone="warning" />}
            {active && !open && <StatusChip label="Not available" tone="neutral" />}
          </ListItemButton>
        </Box>
        {children.length > 0 && expanded && (
          <List disablePadding sx={{ pl: 3 }}>
            {children.map(renderArea)}
          </List>
        )}
      </ListItem>
    );
  };

  return (
    <List>
      <ListItem disablePadding>
        <ListItemButton
          selected={selected === null}
          aria-current={selected === null ? 'true' : undefined}
          onClick={() => onSelect(null)}
        >
          <ListItemText primary="All areas" />
        </ListItemButton>
      </ListItem>
      {areas.map(renderArea)}
    </List>
  );
}
