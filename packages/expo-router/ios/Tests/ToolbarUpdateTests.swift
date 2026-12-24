import RNScreens
import Testing
import UIKit

@testable import ExpoRouter

@Suite("Toolbar updates")
@MainActor
struct ToolbarUpdateTests {
  @Test
  func `sets the toolbar items when the host enters the window`() {
    let screenView = RNSScreenView()
    let window = UIWindow()
    window.addSubview(screenView)

    let host = RouterToolbarHostView(appContext: nil)
    let item = RouterToolbarItemView(appContext: nil)
    item.identifier = "test-item"
    host.mountChildComponentView(item, index: 0)
    screenView.addSubview(host)

    #expect(screenView.controller.toolbarItems?.count == 1)
  }
}
