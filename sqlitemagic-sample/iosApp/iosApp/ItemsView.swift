import Shared
import SwiftUI

struct ItemsView: View {
  let list: TodoList

  @State private var items: [TodoItem] = []
  @State private var observation: Observation?
  @StateObject private var writes = Writes()
  @State private var title = ""
  @State private var query = ""

  var body: some View {
    List {
      Section {
        TextField("New item", text: $title)
          .onSubmit(create)
      }
      ForEach(items, id: \.id) { item in
        Button {
          writes.run {
            _ = try await item.setCompleted(value: !item.completed)
          }
        } label: {
          Label(item.title, systemImage: item.completed ? "checkmark.circle.fill" : "circle")
        }
      }
      .onDelete { offsets in
        let deleted = offsets.map { items[$0] }
        writes.run {
          for item in deleted {
            _ = try await item.remove()
          }
        }
      }
    }
    .navigationTitle(list.name)
    .searchable(text: $query)
    .showsError(of: writes)
    .onAppear(perform: observe)
    .onChange(of: query) { _ in observe() }
    .onDisappear {
      observation?.cancel()
    }
  }

  private func observe() {
    guard let listId = list.id?.int64Value else { return }
    observation?.cancel()
    if query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
      observation = Todos.shared.observeItems(listId: listId) { items = $0 }
    } else {
      observation = Todos.shared.observeMatches(listId: listId, text: query) { matches in
        items = matches.map(\.item)
      }
    }
  }

  private func create() {
    let title = title
    writes.run {
      try await TodoItem.companion.create(list: list, title: title)
      self.title = ""
    }
  }
}
