import { render, screen } from '@testing-library/react-native';
import { Dimensions, StyleSheet } from 'react-native';

jest.mock('expo', () => {
  const { View } = require('react-native');
  return {
    requireNativeView: (_moduleName: string, viewName: string) => (props: object) => (
      <View {...props} testID={viewName} />
    ),
  };
});

// React Native's global typings do not declare `RN$Bridgeless`.
const testGlobal = global as typeof globalThis & { RN$Bridgeless?: boolean };

// `native.tsx` creates its native views only on bridgeless iOS, when the module loads.
testGlobal.RN$Bridgeless = true;

afterAll(() => {
  delete testGlobal.RN$Bridgeless;
});

it('keeps the display contents zoom source wrapper out of hit tests with box-none pointer events', async () => {
  // `require` runs after `RN$Bridgeless` is set. It returns `any`, so the cast restores the module type.
  const { LinkZoomTransitionSource } = require('../native') as typeof import('../native');

  await render(<LinkZoomTransitionSource identifier="zoom-source" />);

  expect(screen.getByTestId('LinkZoomTransitionSource').props.pointerEvents).toBe('box-none');
});

it('limits the first layout of the preview content to the window width', async () => {
  // `require` runs after `RN$Bridgeless` is set. It returns `any`, so the cast restores the module type.
  const { NativeLinkPreviewContent } = require('../native') as typeof import('../native');

  await render(<NativeLinkPreviewContent preferredContentSize={{ width: 0, height: 0 }} />);

  const content = screen.getByTestId('NativeLinkPreviewContentView');
  expect(content).toHaveStyle({ maxWidth: Dimensions.get('window').width });
  // A width in the style would override the size that the native view sets.
  expect(StyleSheet.flatten(content.props.style)).not.toHaveProperty('width');
});
