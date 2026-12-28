import List from '@mui/material/List';
import ListItem from '@mui/material/ListItem';
import ListItemButton from '@mui/material/ListItemButton';
import ListItemText from '@mui/material/ListItemText';
import { NavLink } from 'react-router';

import { useReadableSections } from './navigation';

export function NavigationList({ onSelect }: { onSelect?: () => void }) {
  const sections = useReadableSections();

  return (
    <List>
      {sections.map(({ path, label }) => (
        <ListItem key={path} disablePadding>
          <ListItemButton
            component={NavLink}
            to={path}
            onClick={onSelect}
            sx={{
              '&[aria-current="page"]': { color: 'primary.main', bgcolor: 'action.selected' },
              // The entry spans its panel, so a ring outside it would be cut off at the sides.
              '&.Mui-focusVisible': { outlineOffset: -2 },
            }}
          >
            <ListItemText primary={label} />
          </ListItemButton>
        </ListItem>
      ))}
    </List>
  );
}
