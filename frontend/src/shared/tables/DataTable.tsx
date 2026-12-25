import Paper from '@mui/material/Paper';
import Table from '@mui/material/Table';
import TableBody from '@mui/material/TableBody';
import TableCell from '@mui/material/TableCell';
import TableContainer from '@mui/material/TableContainer';
import TableHead from '@mui/material/TableHead';
import TableRow from '@mui/material/TableRow';
import Typography from '@mui/material/Typography';
import { type ReactNode, useId } from 'react';

export type DataTableColumn<Row> = {
  id: string;
  header: string;
  align?: 'left' | 'right';
  render: (row: Row) => ReactNode;
};

export function DataTable<Row>({
  caption,
  columns,
  rows,
  rowKey,
}: {
  caption: string;
  columns: DataTableColumn<Row>[];
  rows: Row[];
  rowKey: (row: Row) => string;
}) {
  const captionId = useId();

  return (
    // The region takes focus so that the arrow keys can scroll a table wider than the screen.
    <TableContainer component={Paper} role="region" aria-labelledby={captionId} tabIndex={0}>
      <Table>
        <Typography
          component="caption"
          id={captionId}
          color="text.secondary"
          sx={{ captionSide: 'top', textAlign: 'left', px: 2, pt: 2 }}
        >
          {caption}
        </Typography>
        <TableHead>
          <TableRow>
            {columns.map((column) => (
              <TableCell key={column.id} align={column.align}>
                {column.header}
              </TableCell>
            ))}
          </TableRow>
        </TableHead>
        <TableBody>
          {rows.map((row) => (
            <TableRow key={rowKey(row)}>
              {columns.map((column) => (
                <TableCell key={column.id} align={column.align}>
                  {column.render(row)}
                </TableCell>
              ))}
            </TableRow>
          ))}
        </TableBody>
      </Table>
    </TableContainer>
  );
}
