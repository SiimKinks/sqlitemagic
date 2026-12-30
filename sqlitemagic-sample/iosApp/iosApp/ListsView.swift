import Shared
import SwiftUI

struct ListsView: View {
  @State private var summaries: [TodoListSummary] = []
  @State private var observation: Observation?
  @StateObject private var writes = Writes()
  @State private var name = ""

  var body: some View {
    List {
      Section {
        TextField("New list", text: $name)
          .onSubmit(create)
      }
      ForEach(summaries, id: \.list.id) { summary in
        NavigationLink {
          ItemsView(list: summary.list)
        } label: {
          Text(summary.list.name)
        }
        .badge(Int(summary.itemsCount))
      }
      .onDelete { offsets in
        let lists = offsets.map { summaries[$0].list }
        writes.run {
          for list in lists {
            _ = try await list.remove()
          }
        }
      }
    }
    .navigationTitle("Todo lists")
    .showsError(of: writes)
    .onAppear {
      observation = Todos.shared.observeLists { summaries = $0 }
    }
    .onDisappear {
      observation?.cancel()
    }
  }

  private func create() {
    let name = name
    writes.run {
      try await TodoList.companion.create(name: name)
      self.name = ""
    }
  }
}
